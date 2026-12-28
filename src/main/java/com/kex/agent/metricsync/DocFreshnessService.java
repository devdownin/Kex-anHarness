// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.ManifestStore;
import com.kex.agent.manifest.ReceivedManifest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Compare, pour chaque composant ayant un manifeste ARGOS en vigueur dans {@link ManifestStore},
 * le commit déployé au {@code argos_commit_sha} réellement indexé dans Argos RAG.
 *
 * <p>Lecture seule uniquement. Alimente :
 * <ul>
 *   <li>{@code GET /api/agent/supervision/sync/doc-freshness} ;</li>
 *   <li>les métriques Prometheus {@code kex_argos_doc_freshness_components{status}} et
 *       {@code kex_argos_doc_freshness_check_age_seconds} ;</li>
 *   <li>un avertissement ciblé dans {@code InvestigationRunner} lorsque la documentation d'un
 *       composant est {@code STALE} ou {@code MISSING}.</li>
 * </ul></p>
 */
public class DocFreshnessService {

    private static final Logger log = LoggerFactory.getLogger(DocFreshnessService.class);

    public enum FreshnessStatus {
        FRESH, STALE, MISSING, UNKNOWN
    }

    /** Réponse attendue de {@code GET /api/sources/argos-freshness} côté Argos RAG. */
    public record RagComponentSummary(String componentId, String collection, String latestCommitSha,
                                      List<String> docTypes, int documentCount, Instant latestIndexedAt) {
        public RagComponentSummary {
            docTypes = docTypes == null ? List.of() : List.copyOf(docTypes);
        }
    }

    /** Verdict de fraîcheur documentaire d'un composant supervisé. */
    public record ComponentFreshness(String componentId, String manifestCommit, String indexedCommit,
                                     List<String> docTypes, int documentCount, Instant latestIndexedAt,
                                     Instant checkedAt, FreshnessStatus status, String detail) {
        public ComponentFreshness {
            docTypes = docTypes == null ? List.of() : List.copyOf(docTypes);
        }
    }

    /** Contrat d'interrogation HTTP d'Argos RAG (substituable en test). */
    @FunctionalInterface
    public interface RagClient {
        List<RagComponentSummary> fetch(String collection) throws IOException, InterruptedException;
    }

    private final ManifestStore manifests;
    private final DocFreshnessProperties properties;
    private final RagClient client;
    private final Clock clock;
    private final Map<String, ComponentFreshness> latest = new ConcurrentHashMap<>();

    public DocFreshnessService(ManifestStore manifests, DocFreshnessProperties properties,
                               ObjectMapper mapper, Clock clock) {
        this(manifests, properties, httpClient(properties, mapper), clock);
    }

    public DocFreshnessService(ManifestStore manifests, DocFreshnessProperties properties,
                               RagClient client, Clock clock) {
        this.manifests = manifests;
        this.properties = properties;
        this.client = client;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /** Contrôle la fraîcheur documentaire de tous les composants ayant un manifeste en vigueur. */
    public synchronized List<ComponentFreshness> check() {
        if (!properties.configured()) {
            return List.of();
        }
        List<ReceivedManifest> active = manifests.current();
        Map<String, ReceivedManifest> byComponent = new LinkedHashMap<>();
        active.stream()
                .sorted(Comparator.comparing(ReceivedManifest::componentId))
                .forEach(m -> byComponent.put(m.componentId(), m));
        latest.keySet().retainAll(byComponent.keySet());
        if (byComponent.isEmpty()) {
            return List.of();
        }

        Instant now = clock.instant();
        Map<String, RagComponentSummary> indexed = null;
        String ragError = null;
        try {
            List<RagComponentSummary> summaries = client.fetch(properties.collection());
            indexed = new LinkedHashMap<>();
            if (summaries != null) {
                for (RagComponentSummary summary : summaries) {
                    if (summary != null && summary.componentId() != null && !summary.componentId().isBlank()) {
                        indexed.put(summary.componentId().strip(), summary);
                    }
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            ragError = "Argos RAG interrompu : " + ex.getMessage();
        } catch (IOException | RuntimeException ex) {
            ragError = "Argos RAG indisponible : " + ex.getMessage();
            log.warn("ARGOS : contrôle de fraîcheur documentaire impossible : {}", ex.getMessage());
        }

        for (ReceivedManifest manifest : byComponent.values()) {
            ComponentFreshness report = evaluate(manifest, indexed, ragError, now);
            ComponentFreshness previous = latest.put(manifest.componentId(), report);
            if ((report.status() == FreshnessStatus.STALE || report.status() == FreshnessStatus.MISSING)
                    && (previous == null || previous.status() != report.status()
                    || !java.util.Objects.equals(previous.detail(), report.detail()))) {
                log.warn("ARGOS : documentation {} pour {} : {}", report.status(), manifest.componentId(), report.detail());
            }
        }
        return reports();
    }

    public List<ComponentFreshness> reports() {
        return latest.values().stream()
                .sorted(Comparator.comparing(ComponentFreshness::componentId))
                .toList();
    }

    /**
     * Avertissement concis injecté dans le prompt de collecte d'une investigation lorsque la doc
     * indexée du composant est {@code STALE} ou {@code MISSING} (lecture mémoire, zéro appel réseau).
     */
    public String investigationHint(String componentId) {
        if (componentId == null || componentId.isBlank()) return "";
        ComponentFreshness report = latest.get(componentId.strip());
        if (report == null) return "";
        return switch (report.status()) {
            case STALE -> "Attention fraîcheur Argos RAG (STALE) : la documentation indexée pour « "
                    + componentId + " » porte le commit " + valueOrNone(report.indexedCommit())
                    + " alors que le manifeste en vigueur est sur " + valueOrNone(report.manifestCommit())
                    + " — recoupe chaque procédure avec les observations runtime et `docType=\"PR_IMPACT\"`.";
            case MISSING -> "Attention fraîcheur Argos RAG (MISSING) : aucun DEX à jour n'est indexé pour « "
                    + componentId + " » (" + report.detail()
                    + ") — appuie-toi en priorité sur les observations runtime.";
            case FRESH, UNKNOWN -> "";
        };
    }

    private ComponentFreshness evaluate(ReceivedManifest manifest, Map<String, RagComponentSummary> indexed,
                                        String ragError, Instant now) {
        if (indexed == null) {
            return new ComponentFreshness(manifest.componentId(), manifest.commit(), null, List.of(), 0,
                    null, now, FreshnessStatus.UNKNOWN, ragError);
        }
        RagComponentSummary summary = indexed.get(manifest.componentId());
        if (summary == null || summary.documentCount() <= 0) {
            return new ComponentFreshness(manifest.componentId(), manifest.commit(), null, List.of(), 0,
                    null, now, FreshnessStatus.MISSING,
                    "aucun document indexé dans Argos RAG (exécuter `myarchitec rag-export`)");
        }
        if (properties.requireDex() && !summary.docTypes().contains("DEX")) {
            return new ComponentFreshness(manifest.componentId(), manifest.commit(), summary.latestCommitSha(),
                    summary.docTypes(), summary.documentCount(), summary.latestIndexedAt(), now,
                    FreshnessStatus.MISSING, "DEX absent des types indexés " + summary.docTypes());
        }
        if (!commitsMatch(manifest.commit(), summary.latestCommitSha())) {
            return new ComponentFreshness(manifest.componentId(), manifest.commit(), summary.latestCommitSha(),
                    summary.docTypes(), summary.documentCount(), summary.latestIndexedAt(), now,
                    FreshnessStatus.STALE,
                    "documentation indexée sur commit " + valueOrNone(summary.latestCommitSha())
                            + " au lieu du manifeste en vigueur " + valueOrNone(manifest.commit()));
        }
        return new ComponentFreshness(manifest.componentId(), manifest.commit(), summary.latestCommitSha(),
                summary.docTypes(), summary.documentCount(), summary.latestIndexedAt(), now,
                FreshnessStatus.FRESH, "documentation à jour sur le commit " + manifest.commit());
    }

    static boolean commitsMatch(String manifestCommit, String indexedCommit) {
        if (manifestCommit == null || manifestCommit.isBlank() || indexedCommit == null || indexedCommit.isBlank()) {
            return false;
        }
        String a = manifestCommit.strip();
        String b = indexedCommit.strip();
        if (a.equalsIgnoreCase(b)) {
            return true;
        }
        String shorter = a.length() <= b.length() ? a : b;
        String longer = a.length() <= b.length() ? b : a;
        return shorter.length() >= 7 && longer.regionMatches(true, 0, shorter, 0, shorter.length());
    }

    private static String valueOrNone(String value) {
        return value == null || value.isBlank() ? "(inconnu)" : value;
    }

    private static RagClient httpClient(DocFreshnessProperties properties, ObjectMapper mapper) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(properties.timeout()).build();
        return collection -> {
            String base = properties.ragUrl().endsWith("/")
                    ? properties.ragUrl().substring(0, properties.ragUrl().length() - 1)
                    : properties.ragUrl();
            String query = collection == null || collection.isBlank()
                    ? ""
                    : "?collection=" + URLEncoder.encode(collection, StandardCharsets.UTF_8);
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(base + "/api/sources/argos-freshness" + query))
                    .timeout(properties.timeout())
                    .header("Accept", "application/json")
                    .GET();
            if (!properties.apiKey().isBlank()) {
                req.header("X-API-Key", properties.apiKey());
            }
            HttpResponse<String> response = http.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IOException("HTTP " + response.statusCode());
            }
            return mapper.readValue(response.body(), new TypeReference<>() {});
        };
    }
}
