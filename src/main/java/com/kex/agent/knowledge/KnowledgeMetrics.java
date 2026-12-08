// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.knowledge;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Mesures de la base de connaissance. Étiquettes à faible cardinalité uniquement ({@code outcome},
 * {@code reason}) : jamais de locataire, d'identifiant de document ni de source en étiquette.
 */
public final class KnowledgeMetrics {

    private final MeterRegistry registry;

    public KnowledgeMetrics(MeterRegistry registry) {
        this.registry = registry != null ? registry : new SimpleMeterRegistry();
    }

    public static KnowledgeMetrics noop() { return new KnowledgeMetrics(null); }

    void ingested(int documents) {
        Counter.builder("kex.knowledge.ingest.documents").description("Documents ingérés")
                .tag("outcome", "accepted").register(registry).increment(documents);
    }

    /** {@code reason} : batch, size, metadata ou invalid — un refus se compte par appel, pas par document. */
    void rejected(String reason) {
        Counter.builder("kex.knowledge.ingest.rejected").description("Appels d'ingestion refusés")
                .tag("reason", reason).register(registry).increment();
    }

    void deleted(int requested) {
        Counter.builder("kex.knowledge.delete.requested").description("Identifiants dont le retrait est demandé")
                .register(registry).increment(requested);
    }

    void searched(boolean hit) {
        Counter.builder("kex.knowledge.search").description("Recherches documentaires")
                .tag("outcome", hit ? "hit" : "empty").register(registry).increment();
    }
}
