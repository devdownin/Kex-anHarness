// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.util.StringUtils;

/**
 * Compare le commit de chaque manifeste actif au dernier commit indexé dans Argos RAG.
 *
 * <p>Si Argos RAG est injoignable ou renvoie une réponse illisible, chaque composant reçoit
 * {@link DocFreshnessReading.Status#UNKNOWN} afin qu'une panne de l'indexeur ne déclenche jamais de
 * faux positifs {@code MISSING} ou {@code STALE}.
 */
public class DocFreshnessService {

    private final ManifestStore manifests;
    private final DocFreshnessClient client;
    private final Clock clock;
    private final AtomicReference<List<DocFreshnessReading>> latest = new AtomicReference<>(List.of());

    DocFreshnessService(ManifestStore manifests, DocFreshnessClient client, Clock clock) {
        this.manifests = manifests;
        this.client = client;
        this.clock = clock;
    }

    public List<DocFreshnessReading> check() {
        Instant now = clock.instant();
        List<ReceivedManifest> active = manifests.current();
        if (active.isEmpty()) {
            latest.set(List.of());
            return List.of();
        }
        Optional<Map<String, DocFreshnessClient.IndexedComponent>> indexed = client.fetch();
        List<DocFreshnessReading> results = new ArrayList<>(active.size());
        for (ReceivedManifest manifest : active) {
            if (indexed.isEmpty()) {
                results.add(new DocFreshnessReading(
                        manifest.componentId(), manifest.commit(), null, List.of(), 0,
                        DocFreshnessReading.Status.UNKNOWN, now, "Argos RAG indisponible ou illisible"));
                continue;
            }
            DocFreshnessClient.IndexedComponent entry = indexed.get().get(manifest.componentId());
            if (entry == null || entry.documentCount() <= 0) {
                results.add(new DocFreshnessReading(
                        manifest.componentId(), manifest.commit(), null, List.of(), 0,
                        DocFreshnessReading.Status.MISSING, now, "Aucun document indexé pour ce composant"));
                continue;
            }
            List<String> docTypes = entry.docTypes() == null ? List.of() : List.copyOf(entry.docTypes());
            boolean fresh = commitsMatch(manifest.commit(), entry.latestCommitSha());
            results.add(new DocFreshnessReading(
                    manifest.componentId(), manifest.commit(), entry.latestCommitSha(), docTypes,
                    entry.documentCount(),
                    fresh ? DocFreshnessReading.Status.FRESH : DocFreshnessReading.Status.STALE,
                    now,
                    fresh ? null : "Le commit indexé diffère du manifeste en vigueur"));
        }
        List<DocFreshnessReading> snapshot = List.copyOf(results);
        latest.set(snapshot);
        return snapshot;
    }

    public List<DocFreshnessReading> readings() {
        return latest.get();
    }

    /** Retourne le dernier relevé de fraîcheur connu pour un {@code component_id} explicite. */
    public Optional<DocFreshnessReading> readingForComponent(String componentId) {
        if (!StringUtils.hasText(componentId)) {
            return Optional.empty();
        }
        String needle = componentId.trim();
        return latest.get().stream()
                .filter(reading -> needle.equals(reading.componentId()))
                .findFirst();
    }

    /**
     * Avertissement injecté dans {@code InvestigationRunner} lorsque la documentation indexée
     * dans Argos RAG pour le composant investigué est {@code STALE} ou {@code MISSING}.
     */
    public String investigationHint(String componentId) {
        return readingForComponent(componentId).map(reading -> switch (reading.status()) {
            case STALE -> "Attention fraîcheur Argos RAG (STALE) : la documentation indexée pour « "
                    + reading.componentId() + " » porte le commit " + valueOrUnknown(reading.indexedCommit())
                    + " alors que le manifeste en vigueur est sur " + valueOrUnknown(reading.expectedCommit())
                    + " — recoupe chaque procédure avec les observations runtime et `docType=\"PR_IMPACT\"`.";
            case MISSING -> "Attention fraîcheur Argos RAG (MISSING) : aucun DEX à jour n'est indexé pour « "
                    + reading.componentId() + " » (" + valueOrUnknown(reading.reason())
                    + ") — appuie-toi en priorité sur les observations runtime.";
            case FRESH, UNKNOWN -> "";
        }).orElse("");
    }

    static boolean commitsMatch(String manifestCommit, String indexedCommit) {
        if (!StringUtils.hasText(manifestCommit) || !StringUtils.hasText(indexedCommit)) {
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

    private static String valueOrUnknown(String value) {
        return StringUtils.hasText(value) ? value : "(inconnu)";
    }
}
