// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.kex.agent.supervision.RiskLevel;

/**
 * Machine à états d'une investigation (§5.2), à checkpoints : chaque transition est persistée avant
 * d'être rendue, si bien qu'un redémarrage reprend à la dernière transition écrite ({@link #resume}).
 * Le moteur ne raisonne pas : le modèle propose hypothèses et appels d'outils, le moteur décide des
 * transitions à partir de ce qu'il a lui-même enregistré, et le {@link HypothesisEngine} note.
 *
 * <p>Toute lecture et toute écriture portent le locataire : une investigation d'un autre locataire
 * est introuvable, pas refusée, pour ne pas révéler qu'elle existe.
 */
public final class InvestigationEngine {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(InvestigationEngine.class);

    public static final int MIN_HYPOTHESES = 2;
    public static final int MAX_HYPOTHESES = 4;
    private static final DateTimeFormatter ID_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC);

    private final InvestigationRepository repository;
    private final HypothesisEngine hypotheses;
    private final Function<String, InvestigationBudget> budgets;
    private final Set<String> documentaryTools;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    /**
     * @param budgets budget d'un locataire (§6.2)
     * @param documentaryTools outils dont la sortie est un document : elle oriente, elle ne prouve pas
     */
    public InvestigationEngine(InvestigationRepository repository, HypothesisEngine hypotheses,
                               Function<String, InvestigationBudget> budgets, Set<String> documentaryTools, Clock clock) {
        this.repository = repository;
        this.hypotheses = hypotheses;
        this.budgets = budgets;
        this.documentaryTools = documentaryTools.stream().map(HypothesisEngine::normalise).collect(Collectors.toSet());
        this.clock = clock;
    }

    /** Résultat d'une ingestion : l'investigation ouverte, nouvelle ou déjà là (ADR-08). */
    /**
     * @param duplicate même clé de déduplication qu'une investigation ouverte
     * @param correlated rattachée comme signal à une investigation voisine (ADR-08), avec la raison
     */
    public record Ingestion(Investigation investigation, boolean duplicate, String correlated) {
        public Ingestion(Investigation investigation, boolean duplicate) {
            this(investigation, duplicate, null);
        }

        /** Aucune investigation nouvelle : l'alerte est un doublon ou un signal. */
        public boolean attached() {
            return duplicate || correlated != null;
        }
    }

    private volatile AlertCorrelator correlator;

    /** Corrélation topologique et temporelle à l'ingestion ; sans elle, seule la clé de déduplication rapproche. */
    public void correlator(AlertCorrelator correlator) {
        this.correlator = correlator;
    }

    /** Résultat d'une évaluation : le checkpoint et la note de chaque hypothèse. */
    public record Evaluation(Investigation investigation, List<HypothesisEngine.Assessment> assessments) {}

    public static final class BudgetExhaustedException extends IllegalStateException {
        public BudgetExhaustedException(String id, String what) {
            super("Budget de l'investigation " + id + " épuisé : " + what);
        }
    }

    /** Clé de déduplication : locataire, source, nom d'alerte et labels de périmètre, dans un ordre stable. */
    public static String dedupKey(String tenant, String source, String alertName, Map<String, String> scope) {
        String labels = new TreeMap<>(scope == null ? Map.<String, String>of() : scope).entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue()).collect(Collectors.joining(","));
        return String.join("|", tenant, String.valueOf(source), String.valueOf(alertName), labels);
    }

    /** Ouvre une investigation, ou rend celle qui couvre déjà cette alerte. */
    public synchronized Ingestion ingest(String tenant, String source, String alertName, Map<String, String> scope,
                                         Map<String, Object> alert) {
        requireText(tenant, "locataire");
        requireText(alertName, "nom d'alerte");
        String key = dedupKey(tenant, source, alertName, scope);
        Optional<Investigation> open = repository.findOpen(key);
        if (open.isPresent()) return new Ingestion(open.get(), true);
        Instant now = clock.instant();
        AlertCorrelator active = correlator;
        if (active != null) {
            var match = active.correlate(scope, now, repository.list(tenant));
            if (match.isPresent()) {
                Investigation target = match.get().investigation();
                // Alertmanager renvoie une alerte active à chaque repeat_interval : le même signal ne s'ajoute pas deux fois.
                if (target.signals().stream().anyMatch(known -> alertName.equals(known.alertName())
                        && java.util.Objects.equals(source, known.source())
                        && known.scope().equals(scope == null ? Map.of() : scope))) {
                    return new Ingestion(target, true);
                }
                Investigation.Signal signal = new Investigation.Signal(alertName, source, scope, now, match.get().reason());
                return new Ingestion(save(target.withSignal(signal, now)), false, match.get().reason());
            }
        }
        String id = "INV-" + ID_TIME.format(now) + "-" + HexFormat.of().formatHex(bytes(3));
        // Le nom et la source restent lisibles dans le checkpoint, sans relire la clé de déduplication.
        Map<String, Object> received = new java.util.LinkedHashMap<>(alert == null ? Map.of() : alert);
        received.putIfAbsent("alert_name", alertName);
        if (source != null) received.putIfAbsent("source", source);
        // Le périmètre d'ouverture est gardé : c'est lui que la mémoire épisodique rapproche.
        if (scope != null && !scope.isEmpty()) received.putIfAbsent("scope", Map.copyOf(scope));
        Investigation created = new Investigation(id, tenant, key, InvestigationState.INGESTED, received,
                budgets.apply(tenant), now, null, now, 0, 0, List.of(), List.of(),
                List.of(new InvestigationEvent(null, InvestigationState.INGESTED, now, "alerte " + alertName)), null, 0);
        try {
            repository.save(created);
        }
        catch (InvestigationRepository.CheckpointConflictException ex) {
            // Une autre réplique a ouvert la même alerte entre la lecture et l'écriture (ADR-08).
            return repository.findOpen(key).map(existing -> new Ingestion(existing, true)).orElseThrow(() -> ex);
        }
        return new Ingestion(created, false);
    }

    /**
     * La source annonce la fin d'une alerte. Une investigation encore à l'état reçu est annulée : rien
     * n'a été dépensé, et l'ouvrir ensuite chercherait la cause d'un symptôme disparu. Une
     * investigation déjà triée ou en cours est laissée telle quelle — un symptôme qui cesse
     * n'explique pas sa cause, et c'est à l'opérateur de clore.
     *
     * @return l'investigation ouverte qui couvrait l'alerte, annulée ou non ; vide si aucune
     */
    public synchronized Optional<Investigation> resolved(String tenant, String source, String alertName,
                                                         Map<String, String> scope, String reason) {
        requireText(tenant, "locataire");
        requireText(alertName, "nom d'alerte");
        // La clé porte le locataire : une alerte d'un autre locataire ne peut pas être trouvée ici.
        Optional<Investigation> open = repository.findOpen(dedupKey(tenant, source, alertName, scope));
        if (open.isEmpty() || open.get().state() != InvestigationState.INGESTED) return open;
        // D'autres alertes s'y sont rattachées : l'annuler les ferait taire alors qu'elles sont peut-être actives.
        if (!open.get().signals().isEmpty()) return open;
        return Optional.of(save(open.get().transition(InvestigationState.CANCELLED, clock.instant(), reason)));
    }

    /** Périmètre et budget initialisés : l'horloge du budget part d'ici. */
    public synchronized Investigation triage(String tenant, String id) {
        return save(load(tenant, id).transition(InvestigationState.TRIAGED, clock.instant(), "périmètre et budget initialisés"));
    }

    /** Annulation opérateur, doublon ou alerte résolue avant le triage. */
    public synchronized Investigation cancel(String tenant, String id, String reason) {
        return save(load(tenant, id).transition(InvestigationState.CANCELLED, clock.instant(), reason));
    }

    /**
     * Pose 2 à 4 hypothèses concurrentes et ouvre la collecte. Les scores et statuts que le modèle a
     * pu écrire sont recalculés : aucune preuve n'est encore enregistrée.
     */
    public synchronized Investigation hypothesize(String tenant, String id, List<Hypothesis> proposed) {
        checkSet(proposed);
        Instant now = clock.instant();
        Investigation current = save(load(tenant, id).transition(InvestigationState.HYPOTHESIZING, now,
                proposed.size() + " hypothèses concurrentes"));
        List<Hypothesis> scored = hypotheses.assess(proposed, current.observations()).stream()
                .map(HypothesisEngine.Assessment::hypothesis).toList();
        return save(save(current.withHypotheses(scored, null, now))
                .transition(InvestigationState.INVESTIGATING, now, "collecte bornée ouverte"));
    }

    /** Refuse un nouvel appel d'outil quand le budget est épuisé : l'appel ne doit pas partir. */
    public synchronized void ensureBudget(String tenant, String id) {
        Investigation current = load(tenant, id);
        String exhausted = current.exhausted(clock.instant());
        if (exhausted != null) throw new BudgetExhaustedException(id, exhausted);
    }

    /**
     * Enregistre un appel d'outil fait pendant la collecte et lui donne un identifiant de preuve. Un
     * appel déjà parti est toujours compté, même s'il dépasse le budget : la comptabilité dit ce qui a
     * été dépensé, {@link #ensureBudget} empêche le suivant.
     */
    public synchronized ToolObservation record(String tenant, String id, String tool, ToolEnvelope envelope,
                                               boolean measured, long tokens) {
        Investigation current = load(tenant, id);
        if (current.state() != InvestigationState.INVESTIGATING) {
            throw new IllegalStateException("Aucune collecte en cours pour " + id + " (état " + current.state() + ")");
        }
        Instant now = clock.instant();
        ToolObservation observation = new ToolObservation("EV-%03d".formatted(current.observations().size() + 1), tool,
                envelope.provenance().source(), envelope.status(), envelope.provenance().executedAt(), measured,
                documentaryTools.contains(HypothesisEngine.normalise(tool)), envelope.coverage().stopReason().name());
        save(current.withObservation(observation, Math.max(0, tokens), now));
        return observation;
    }

    /** Jetons facturés hors appel d'outil (tours de raisonnement du modèle). */
    public synchronized Investigation recordTokens(String tenant, String id, long tokens) {
        return save(load(tenant, id).withTokens(Math.max(0, tokens), clock.instant()));
    }

    /**
     * Confronte les hypothèses révisées aux preuves enregistrées. Une hypothèse confirmée fige le
     * diagnostic ; sinon on repart collecter tant qu'il reste du budget, et on escalade quand il n'en
     * reste plus — avec la fiche telle qu'elle est, pour que l'humain ne reparte pas de zéro.
     */
    public synchronized Evaluation evaluate(String tenant, String id, List<Hypothesis> revised) {
        Investigation loaded = load(tenant, id);
        List<Hypothesis> candidates = revised == null || revised.isEmpty() ? loaded.hypotheses() : revised;
        checkSet(candidates);
        Instant now = clock.instant();
        Investigation current = save(loaded.transition(InvestigationState.EVALUATING, now, "preuves confrontées"));
        List<HypothesisEngine.Assessment> assessments = hypotheses.assess(candidates, current.observations());
        List<Hypothesis> scored = assessments.stream().map(HypothesisEngine.Assessment::hypothesis).toList();

        Optional<Hypothesis> confirmed = scored.stream().filter(h -> h.status() == HypothesisStatus.CONFIRMED)
                .max(Comparator.comparing(Hypothesis::confidenceScore));
        if (confirmed.isPresent()) {
            Hypothesis retained = confirmed.get();
            return new Evaluation(save(save(current.withHypotheses(scored, retained.hypothesisId(), now))
                    .transition(InvestigationState.DIAGNOSED, now, retained.hypothesisId() + " confirmée à "
                            + retained.confidenceScore())), assessments);
        }
        String exhausted = current.exhausted(now);
        if (exhausted != null) {
            List<Hypothesis> frozen = scored.stream().map(HypothesisEngine::inconclusive).toList();
            return new Evaluation(save(save(current.withHypotheses(frozen, null, now))
                    .transition(InvestigationState.ESCALATED, now, "budget épuisé : " + exhausted)), assessments);
        }
        return new Evaluation(save(save(current.withHypotheses(scored, null, now))
                .transition(InvestigationState.INVESTIGATING, now, "preuves insuffisantes, budget disponible")), assessments);
    }

    /** Blocage déclaré pendant la collecte (outil indispensable indisponible, opérateur) : escalade. */
    public synchronized Investigation escalate(String tenant, String id, String reason) {
        Investigation current = load(tenant, id);
        Instant now = clock.instant();
        if (current.state() == InvestigationState.INVESTIGATING) {
            current = save(current.transition(InvestigationState.EVALUATING, now, "évaluation avant escalade"));
        }
        List<Hypothesis> frozen = current.hypotheses().stream().map(HypothesisEngine::inconclusive).toList();
        return save(save(current.withHypotheses(frozen, current.diagnosis(), now))
                .transition(InvestigationState.ESCALATED, now, reason));
    }

    /** Diagnostic figé : où il va selon l'action proposée (§5.2, matrice N0–N3). */
    public synchronized Investigation conclude(String tenant, String id, RiskLevel proposed, boolean autonomyGranted) {
        InvestigationState next = InvestigationState.afterDiagnosis(proposed, autonomyGranted);
        return save(load(tenant, id).transition(next, clock.instant(),
                proposed == null ? "aucune action proposée" : "action " + proposed + " proposée"));
    }

    /** Prévenu quand une investigation atteint {@code CLOSED} ; c'est là que la mémoire épisodique écrit. */
    @FunctionalInterface
    public interface ClosedListener {
        void closed(Investigation investigation, String runbookId, String resolution, String actor);
    }

    private volatile ClosedListener closedListener;

    public void onClosed(ClosedListener listener) {
        this.closedListener = listener;
    }

    /**
     * Verdict humain sur un diagnostic sans action (ou à action N3) : confirmé, l'investigation est
     * close et capitalisée ; infirmé, elle est escaladée avec la fiche telle qu'elle est. Le motif est
     * exigé dans les deux cas, et le runbook que l'opérateur désigne est retenu avec l'incident.
     */
    public Investigation confirm(String tenant, String id, boolean confirmed, String reason, String runbookId) {
        return confirm(tenant, id, confirmed, reason, runbookId, null);
    }

    /** @param actor opérateur authentifié qui tranche ; transmis à la mémoire épisodique comme validateur */
    public synchronized Investigation confirm(String tenant, String id, boolean confirmed, String reason, String runbookId,
                                              String actor) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Un motif est requis");
        Investigation current = load(tenant, id);
        if (current.state() != InvestigationState.CONFIRMING) {
            throw new IllegalStateException("Seul un diagnostic en attente de confirmation se confirme (état " + current.state() + ")");
        }
        if (!confirmed) return escalate(tenant, id, reason.strip());
        Investigation closed = save(current.transition(InvestigationState.CLOSED, clock.instant(), reason.strip()));
        ClosedListener listener = closedListener;
        if (listener != null) {
            try {
                listener.closed(closed, runbookId, reason.strip(), actor);
            }
            catch (RuntimeException ex) {
                // La clôture est écrite ; une mémoire indisponible ne la défait pas, elle se dit.
                log.warn("Investigation {} close mais non retenue en mémoire épisodique : {}", id, ex.getMessage());
            }
        }
        return closed;
    }

    /** Dernier checkpoint écrit ; c'est de là qu'une investigation reprend après un redémarrage. */
    public Optional<Investigation> resume(String tenant, String id) {
        return repository.find(id).filter(investigation -> investigation.tenant().equals(tenant));
    }

    public List<Investigation> list(String tenant) {
        return repository.list(tenant);
    }

    private Investigation load(String tenant, String id) {
        return resume(tenant, id).orElseThrow(() -> new IllegalArgumentException("Investigation introuvable : " + id));
    }

    private Investigation save(Investigation investigation) {
        repository.save(investigation);
        return investigation;
    }

    private static void checkSet(List<Hypothesis> set) {
        if (set == null || set.size() < MIN_HYPOTHESES || set.size() > MAX_HYPOTHESES) {
            throw new IllegalArgumentException("Une investigation confronte de " + MIN_HYPOTHESES + " à " + MAX_HYPOTHESES
                    + " hypothèses concurrentes");
        }
        Set<String> ids = new HashSet<>();
        for (Hypothesis hypothesis : set) {
            if (!ids.add(hypothesis.hypothesisId())) {
                throw new IllegalArgumentException("Identifiant d'hypothèse en double : " + hypothesis.hypothesisId());
            }
        }
    }

    private static void requireText(String value, String what) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Une investigation porte un " + what);
    }

    private byte[] bytes(int count) {
        byte[] result = new byte[count];
        random.nextBytes(result);
        return result;
    }
}
