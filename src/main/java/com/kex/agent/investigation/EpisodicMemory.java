// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;

/**
 * Mémoire épisodique (§5.4, ADR-04) : les incidents résolus d'un locataire, et rien d'autre.
 * <ul>
 *   <li><b>Écriture</b> : seulement depuis une investigation {@code CLOSED}, que la table de
 *       transitions n'atteint qu'après une vérification ou une confirmation humaine ; une
 *       investigation escaladée, annulée ou encore ouverte n'y entre jamais.</li>
 *   <li><b>Contenu</b> : masqué avant l'écriture, que le masquage des sorties d'outils soit allumé
 *       ou non — un incident vit plus longtemps qu'une réponse, et le §6.2 exige qu'aucune donnée
 *       personnelle n'y entre en clair.</li>
 *   <li><b>Rétention</b> : au-delà de {@code retention}, un incident n'est plus rendu et il est
 *       purgé ; l'effacement d'un incident désigné est immédiat.</li>
 * </ul>
 * Ce qu'elle rend oriente une investigation ; un souvenir ne prouve rien (§5.3).
 */
public final class EpisodicMemory {

    /** Un incident retrouvé et ce qui le rapproche de la recherche. */
    public record Match(IncidentRecord incident, double similarity, List<String> reasons) {}

    private static final Logger log = LoggerFactory.getLogger(EpisodicMemory.class);
    static final double MIN_VECTOR_SIMILARITY = 0.25;
    private static final int MAX_EMBEDDING_CACHE = 512;

    private static final Set<String> STOP_WORDS = Set.of("le", "la", "les", "de", "des", "du", "un", "une", "sur", "et",
            "en", "par", "pour", "au", "aux", "the", "of", "on", "and", "a", "to", "in", "is");

    private final IncidentStore store;
    private final ToolOutputScrubber scrubber;
    private final Duration retention;
    private final Clock clock;
    private final EmbeddingModel embeddings;
    private final MeterRegistry meters;
    private final Map<String, float[]> embeddingCache = new ConcurrentHashMap<>();

    public EpisodicMemory(IncidentStore store, ToolOutputScrubber scrubber, Duration retention, Clock clock) {
        this(store, scrubber, retention, clock, null, null);
    }

    public EpisodicMemory(IncidentStore store, ToolOutputScrubber scrubber, Duration retention, Clock clock,
                          EmbeddingModel embeddings) {
        this(store, scrubber, retention, clock, embeddings, null);
    }

    public EpisodicMemory(IncidentStore store, ToolOutputScrubber scrubber, Duration retention, Clock clock,
                          EmbeddingModel embeddings, MeterRegistry meters) {
        if (retention == null || retention.isNegative() || retention.isZero()) {
            throw new IllegalArgumentException("La rétention de la mémoire épisodique doit être positive");
        }
        this.store = store;
        this.scrubber = scrubber == null ? new ToolOutputScrubber() : scrubber;
        this.retention = retention;
        this.clock = clock;
        this.embeddings = embeddings;
        this.meters = meters;
    }

    /** Indique si le 5e canal vectoriel ({@link QueryIntentRouter.Channel#VECTOR}) est disponible. */
    public boolean hasEmbeddings() {
        return embeddings != null;
    }

    /** Identifiant d'incident d'une investigation : stable, pour que la capture soit idempotente. */
    public static String incidentId(String investigationId) {
        return "INC-" + (investigationId.startsWith("INV-") ? investigationId.substring(4) : investigationId);
    }

    /**
     * Retient une investigation close. Rend l'incident écrit, ou {@code null} quand il n'y a rien à
     * retenir (pas close, sans diagnostic, ou déjà retenue).
     */
    public IncidentRecord capture(Investigation investigation, String runbookId, String resolution) {
        return capture(investigation, runbookId, resolution, null);
    }

    /**
     * Comme {@link #capture(Investigation, String, String)}, en retenant l'opérateur qui a confirmé :
     * la console sépare ainsi ce qu'un humain a validé de ce que l'agent a seulement proposé, sans
     * relire le motif libre pour en extraire un nom.
     */
    public IncidentRecord capture(Investigation investigation, String runbookId, String resolution, String validatedBy) {
        if (investigation.state() != InvestigationState.CLOSED || investigation.diagnosis() == null) return null;
        Hypothesis retained = investigation.hypotheses().stream()
                .filter(h -> h.hypothesisId().equals(investigation.diagnosis())).findFirst().orElse(null);
        if (retained == null) return null;
        Map<String, ToolObservation> ledger = new LinkedHashMap<>();
        investigation.observations().forEach(o -> ledger.put(o.evidenceId(), o));
        List<String> tools = retained.supportingEvidence().stream()
                .map(e -> e.evidenceId() == null ? null : ledger.get(e.evidenceId()))
                .filter(o -> o != null && o.countable()).map(ToolObservation::tool).distinct().toList();
        Instant closedAt = investigation.events().isEmpty() ? clock.instant() : investigation.events().getLast().at();
        IncidentRecord incident = new IncidentRecord(incidentId(investigation.id()), investigation.tenant(),
                investigation.id(), closedAt, scrub(text(investigation.alert().get("alert_name"))),
                scope(investigation.alert()), scrub(symptoms(investigation.alert())), scrub(retained.statement()), tools,
                runbookId == null || runbookId.isBlank() ? null : runbookId.strip(), scrub(resolution),
                validatedBy == null || validatedBy.isBlank() ? null : validatedBy.strip());
        // La purge suit les écritures plutôt qu'un @Scheduled nu (ADR-07) : sans écriture, rien de
        // nouveau ne vieillit, et la lecture filtre déjà ce qui a dépassé la rétention.
        purge();
        return store.save(incident) ? incident : null;
    }

    /**
     * Incidents du locataire proches de la recherche, du plus proche au plus lointain. Même alerte,
     * labels de périmètre partagés et mots communs aux symptômes et à la cause : une heuristique
     * lisible, que {@code reasons} détaille, et non un score de vérité.
     */
    public List<Match> search(String tenant, String alertName, Map<String, String> scope, String query, int limit) {
        Instant cutoff = clock.instant().minus(retention);
        Set<String> words = words(query);
        Map<String, String> wanted = scope == null ? Map.of() : scope;
        return store.list(tenant).stream().filter(incident -> !incident.closedAt().isBefore(cutoff)).map(incident -> {
            double score = 0;
            List<String> reasons = new java.util.ArrayList<>();
            if (alertName != null && alertName.equalsIgnoreCase(incident.alertName())) {
                score += 0.5;
                reasons.add("même alerte");
            }
            long shared = wanted.entrySet().stream()
                    .filter(entry -> Objects.equals(entry.getValue(), incident.scope().get(entry.getKey()))).count();
            if (shared > 0) {
                score += Math.min(0.3, 0.1 * shared);
                reasons.add(shared + " label(s) de périmètre en commun");
            }
            if (!words.isEmpty()) {
                Set<String> known = words(incident.symptoms() + " " + incident.rootCause());
                long common = words.stream().filter(known::contains).count();
                if (common > 0) {
                    score += 0.2 * common / words.size();
                    reasons.add(common + " mot(s) en commun");
                }
            }
            return new Match(incident, Math.round(score * 100) / 100.0, List.copyOf(reasons));
        }).filter(match -> match.similarity() > 0)
                .sorted(Comparator.comparingDouble(Match::similarity).reversed()
                        .thenComparing(match -> match.incident().closedAt(), Comparator.reverseOrder()))
                .limit(Math.max(1, Math.min(limit, 20))).toList();
    }

    /**
     * Recherche hybride multi-canaux (lexical + topologie 1–2 sauts via {@link TopologyGraph} +
     * fraîcheur temporelle + runbook validé) fusionnée par RRF pondéré ({@link HybridRecallFusion})
     * et pondérée par {@link QueryIntentRouter}. Fait remonter un incident résolu sur un service
     * voisin amont/aval même si le nom du topic diffère.
     */
    public List<Match> searchHybrid(String tenant, String alertName, Map<String, String> scope,
                                    String query, TopologyGraph topology, int limit) {
        Instant now = clock.instant();
        Instant cutoff = now.minus(retention);
        List<IncidentRecord> pool = store.list(tenant).stream()
                .filter(incident -> !incident.closedAt().isBefore(cutoff))
                .toList();
        if (pool.isEmpty()) return List.of();

        Map<String, IncidentRecord> byId = new LinkedHashMap<>();
        pool.forEach(inc -> byId.put(inc.incidentId(), inc));

        String combinedQuery = ((alertName == null ? "" : alertName) + " " + (query == null ? "" : query)).strip();
        QueryIntentRouter.RoutingPlan plan = QueryIntentRouter.route(combinedQuery);
        Set<String> queryWords = words(query);
        Map<String, String> wanted = scope == null ? Map.of() : scope;
        Map<String, Integer> topoNeighbours = topology == null || topology.isEmpty() || wanted.isEmpty()
                ? Map.of()
                : topology.neighbourhood(wanted.values(), 2);

        List<HybridRecallFusion.Candidate> lexicalHits = new java.util.ArrayList<>();
        List<HybridRecallFusion.Candidate> vectorHits = vectorCandidates(combinedQuery, pool);
        Set<String> vectorIds = vectorHits.stream()
                .map(HybridRecallFusion.Candidate::id)
                .collect(Collectors.toSet());
        List<HybridRecallFusion.Candidate> topoHits = new java.util.ArrayList<>();
        List<HybridRecallFusion.Candidate> temporalHits = new java.util.ArrayList<>();
        List<HybridRecallFusion.Candidate> guardrailHits = new java.util.ArrayList<>();

        for (IncidentRecord inc : pool) {
            // Canal lexical : même alerte + mots communs sur symptômes, cause et résolution.
            double lex = 0.0;
            List<String> lexReasons = new java.util.ArrayList<>();
            if (alertName != null && !alertName.isBlank() && alertName.equalsIgnoreCase(inc.alertName())) {
                lex += 0.6;
                lexReasons.add("même alerte");
            }
            if (!queryWords.isEmpty()) {
                Set<String> known = words(inc.symptoms() + " " + inc.rootCause() + " "
                        + (inc.resolution() == null ? "" : inc.resolution()));
                long common = queryWords.stream().filter(known::contains).count();
                if (common > 0) {
                    lex += 0.4 * common / queryWords.size();
                    lexReasons.add(common + " mot(s) en commun");
                }
            }
            if (lex > 0.0) {
                lexicalHits.add(new HybridRecallFusion.Candidate(inc.incidentId(), lex, lexReasons));
            }

            // Canal topologique : périmètre direct + voisinage 1–2 sauts dans TopologyGraph.
            double topo = 0.0;
            String topoReason = null;
            long shared = wanted.entrySet().stream()
                    .filter(entry -> Objects.equals(entry.getValue(), inc.scope().get(entry.getKey()))).count();
            if (shared > 0) {
                topo = Math.min(1.0, 0.5 + 0.2 * shared);
                topoReason = shared + " label(s) de périmètre en commun";
            }
            else if (!topoNeighbours.isEmpty()) {
                int bestHop = Integer.MAX_VALUE;
                String matchedNode = null;
                for (String value : inc.scope().values()) {
                    Integer hop = topoNeighbours.get(value);
                    if (hop != null && hop < bestHop) {
                        bestHop = hop;
                        matchedNode = value;
                    }
                }
                if (matchedNode != null) {
                    topo = Math.pow(0.65, bestHop);
                    topoReason = "voisin topologique (" + bestHop + " saut(s)) : " + matchedNode;
                }
            }
            if (topo > 0.0) {
                topoHits.add(new HybridRecallFusion.Candidate(inc.incidentId(), topo, topoReason));
            }

            // Canal temporel + garde-fou runbook (uniquement si un signal lexical, topologique ou vectoriel existe).
            if (lex > 0.0 || topo > 0.0 || vectorIds.contains(inc.incidentId())) {
                double ageDays = Math.max(0.0, Duration.between(inc.closedAt(), now).toSeconds() / 86_400.0);
                double recency = Math.exp(-ageDays / 30.0);
                temporalHits.add(new HybridRecallFusion.Candidate(inc.incidentId(), recency, List.of()));
                if (inc.runbookId() != null && !inc.runbookId().isBlank()) {
                    guardrailHits.add(new HybridRecallFusion.Candidate(inc.incidentId(), 1.0,
                            "runbook validé : " + inc.runbookId()));
                }
            }
        }

        lexicalHits.sort(Comparator.comparingDouble(HybridRecallFusion.Candidate::rawScore).reversed());
        topoHits.sort(Comparator.comparingDouble(HybridRecallFusion.Candidate::rawScore).reversed());
        temporalHits.sort(Comparator.comparingDouble(HybridRecallFusion.Candidate::rawScore).reversed());

        Map<QueryIntentRouter.Channel, List<HybridRecallFusion.Candidate>> channels = new java.util.EnumMap<>(QueryIntentRouter.Channel.class);
        channels.put(QueryIntentRouter.Channel.LEXICAL, lexicalHits);
        if (!vectorHits.isEmpty()) {
            channels.put(QueryIntentRouter.Channel.VECTOR, vectorHits);
        }
        channels.put(QueryIntentRouter.Channel.TOPOLOGY, topoHits);
        channels.put(QueryIntentRouter.Channel.TEMPORAL, temporalHits);
        channels.put(QueryIntentRouter.Channel.GUARDRAIL, guardrailHits);
        recordHybridMetrics(plan.intent(), channels);

        List<HybridRecallFusion.FusedItem> fused = HybridRecallFusion.fuse(channels, plan, List.of());
        if (fused.isEmpty()) return List.of();
        double maxScore = fused.getFirst().score();
        return fused.stream()
                .limit(Math.max(1, Math.min(limit, 20)))
                .map(item -> {
                    double normalized = maxScore <= 0.0 ? 0.0 : Math.min(1.0, Math.round((item.score() / maxScore) * 100.0) / 100.0);
                    List<String> reasons = new java.util.ArrayList<>(item.reasons());
                    if (item.channels().size() >= 2) {
                        reasons.add("convergence " + item.channels().size() + " canaux");
                    }
                    return new Match(byId.get(item.id()), normalized, List.copyOf(reasons));
                })
                .toList();
    }

    private void recordHybridMetrics(QueryIntentRouter.Intent intent,
                                     Map<QueryIntentRouter.Channel, List<HybridRecallFusion.Candidate>> channels) {
        if (meters == null) return;
        Counter.builder("kex.recall.intent")
                .description("Distribution des intentions classées par QueryIntentRouter lors du rappel hybride")
                .tag("intent", intent.name().toLowerCase(Locale.ROOT))
                .register(meters)
                .increment();
        channels.forEach((channel, hits) -> {
            if (hits != null && !hits.isEmpty()) {
                Counter.builder("kex.recall.channel.hits")
                        .description("Recherches hybrides ayant produit au moins un candidat par canal RRF")
                        .tag("channel", channel.name().toLowerCase(Locale.ROOT))
                        .register(meters)
                        .increment();
            }
        });
    }

    /**
     * Canal 5 ({@link QueryIntentRouter.Channel#VECTOR}) : similarité cosinus sur les embeddings
     * d'incidents lorsqu'un {@link EmbeddingModel} est branché. En cas d'indisponibilité du
     * fournisseur d'embeddings, dégrade silencieusement vers les 4 autres canaux déterministes.
     */
    private List<HybridRecallFusion.Candidate> vectorCandidates(String queryText, List<IncidentRecord> pool) {
        if (embeddings == null || queryText == null || queryText.isBlank() || pool.isEmpty()) {
            return List.of();
        }
        try {
            float[] queryVec = embeddings.embed(queryText);
            if (queryVec == null || queryVec.length == 0) {
                return List.of();
            }
            List<HybridRecallFusion.Candidate> hits = new java.util.ArrayList<>();
            for (IncidentRecord inc : pool) {
                float[] incVec = incidentEmbedding(inc);
                if (incVec == null || incVec.length != queryVec.length) continue;
                double sim = cosine(queryVec, incVec);
                if (sim >= MIN_VECTOR_SIMILARITY) {
                    hits.add(new HybridRecallFusion.Candidate(inc.incidentId(), sim, "proximité vectorielle"));
                }
            }
            hits.sort(Comparator.comparingDouble(HybridRecallFusion.Candidate::rawScore).reversed());
            return hits;
        }
        catch (RuntimeException ex) {
            if (meters != null) {
                Counter.builder("kex.recall.vector.fallback")
                        .description("Replis du canal vectoriel épisodique vers les 4 canaux déterministes")
                        .register(meters)
                        .increment();
            }
            log.debug("Canal vectoriel épisodique indisponible, repli sur 4 canaux : {}", ex.getClass().getSimpleName());
            return List.of();
        }
    }

    private float[] incidentEmbedding(IncidentRecord inc) {
        float[] cached = embeddingCache.get(inc.incidentId());
        if (cached != null) {
            return cached;
        }
        String text = String.join(" ",
                inc.alertName() == null ? "" : inc.alertName(),
                inc.symptoms() == null ? "" : inc.symptoms(),
                inc.rootCause() == null ? "" : inc.rootCause(),
                inc.resolution() == null ? "" : inc.resolution()).strip();
        if (text.isEmpty()) {
            return null;
        }
        float[] vec = embeddings.embed(text);
        if (vec != null && vec.length > 0) {
            if (embeddingCache.size() >= MAX_EMBEDDING_CACHE) {
                embeddingCache.clear();
            }
            embeddingCache.put(inc.incidentId(), vec);
        }
        return vec;
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom <= 1e-12 ? 0.0 : dot / denom;
    }

    /** Incidents du locataire encore dans la rétention, les plus récents d'abord. */
    public List<IncidentRecord> list(String tenant) {
        Instant cutoff = clock.instant().minus(retention);
        return store.list(tenant).stream().filter(incident -> !incident.closedAt().isBefore(cutoff)).toList();
    }

    /** Droit à l'effacement : l'incident disparaît, pour toutes les recherches à venir. */
    public boolean forget(String tenant, String incidentId) {
        embeddingCache.remove(incidentId);
        return store.delete(tenant, incidentId);
    }

    /** Purge ce qui a dépassé la rétention ; rend le nombre d'incidents effacés. */
    public int purge() {
        int removed = store.purgeBefore(clock.instant().minus(retention));
        if (removed > 0) {
            embeddingCache.clear();
        }
        return removed;
    }

    public Duration retention() {
        return retention;
    }

    private String scrub(String text) {
        return text == null ? null : scrubber.scrub(text).text();
    }

    private static String symptoms(Map<String, Object> alert) {
        if (alert.get("annotations") instanceof Map<?, ?> annotations) {
            String summary = text(annotations.get("summary"));
            String description = text(annotations.get("description"));
            if (summary != null || description != null) {
                return Arrays.stream(new String[] {summary, description}).filter(Objects::nonNull)
                        .collect(Collectors.joining(" — "));
            }
        }
        return text(alert.get("alert_name"));
    }

    /** Labels de périmètre : ceux de l'alerte ({@code labels}), sinon ceux de l'ouverture ({@code scope}). */
    public static Map<String, String> scope(Map<String, Object> alert) {
        Object labels = alert.get("labels") instanceof Map<?, ?> map ? map : alert.get("scope");
        if (!(labels instanceof Map<?, ?> map)) return Map.of();
        Map<String, String> result = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (key != null && value != null && !(value instanceof Map<?, ?>) && !(value instanceof List<?>)) {
                result.put(String.valueOf(key), String.valueOf(value));
            }
        });
        return result;
    }

    private static String text(Object value) {
        return value instanceof String text && !text.isBlank() ? text.strip() : null;
    }

    static Set<String> words(String text) {
        if (text == null) return Set.of();
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}_]+"))
                .filter(word -> word.length() > 2 && !STOP_WORDS.contains(word)).collect(Collectors.toSet());
    }
}
