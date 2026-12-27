// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import com.kex.agent.manifest.InMemoryManifestStore;
import com.kex.agent.manifest.ManifestOrigin;
import com.kex.agent.manifest.ManifestStatus;
import com.kex.agent.manifest.ReceivedManifest;
import com.kex.agent.metricsync.DocFreshnessService.ComponentFreshness;
import com.kex.agent.metricsync.DocFreshnessService.FreshnessStatus;
import com.kex.agent.metricsync.DocFreshnessService.RagComponentSummary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DocFreshnessServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-27T16:00:00Z");
    private static final Clock FIXED = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void classe_fresh_stale_et_missing_et_expose_les_jauges_et_indices_dinvestigation() {
        InMemoryManifestStore store = new InMemoryManifestStore();
        store.insert(manifest("order-service", "abcdef1234567890"));
        store.insert(manifest("billing-api", "9999999abcdef012"));
        store.insert(manifest("shipping-api", "1111111abcdef012"));
        store.insert(manifest("catalog-api", "2222222abcdef012"));

        DocFreshnessProperties props = new DocFreshnessProperties(true, "http://spectra:8080", "k",
                "argos_architecture", Duration.ofSeconds(5), Duration.ofMinutes(5), true);
        DocFreshnessService service = new DocFreshnessService(store, props, collection -> List.of(
                new RagComponentSummary("order-service", collection, "abcdef1", List.of("DAT", "DEX"), 2, NOW),
                new RagComponentSummary("billing-api", collection, "oldcommit99", List.of("DEX"), 1, NOW.minusSeconds(3600)),
                new RagComponentSummary("shipping-api", collection, "1111111abcdef012", List.of("DAT"), 1, NOW)),
                FIXED);

        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        new DocFreshnessConfig().argosDocFreshnessMetrics(service, FIXED).bindTo(meters);

        List<ComponentFreshness> reports = service.check();
        assertThat(reports).hasSize(4);

        assertThat(byId(reports, "order-service").status()).isEqualTo(FreshnessStatus.FRESH);
        assertThat(byId(reports, "billing-api").status()).isEqualTo(FreshnessStatus.STALE);
        assertThat(byId(reports, "shipping-api").status()).isEqualTo(FreshnessStatus.MISSING);
        assertThat(byId(reports, "catalog-api").status()).isEqualTo(FreshnessStatus.MISSING);

        assertThat(service.investigationHint("order-service")).isEmpty();
        assertThat(service.investigationHint("billing-api"))
                .contains("STALE").contains("oldcommit99").contains("9999999abcdef012").contains("PR_IMPACT");
        assertThat(service.investigationHint("catalog-api"))
                .contains("MISSING").contains("catalog-api");

        assertThat(meters.get("kex.argos.doc.freshness.components").tag("status", "FRESH").gauge().value()).isEqualTo(1.0);
        assertThat(meters.get("kex.argos.doc.freshness.components").tag("status", "STALE").gauge().value()).isEqualTo(1.0);
        assertThat(meters.get("kex.argos.doc.freshness.components").tag("status", "MISSING").gauge().value()).isEqualTo(2.0);
        assertThat(meters.get("kex.argos.doc.freshness.components").tag("status", "UNKNOWN").gauge().value()).isEqualTo(0.0);
    }

    @Test
    void classe_unknown_quand_argos_rag_est_injoignable_et_reste_inerte_sans_url() {
        InMemoryManifestStore store = new InMemoryManifestStore();
        store.insert(manifest("order-service", "abcdef123456"));

        DocFreshnessProperties unconfigured = new DocFreshnessProperties(true, "", "", "argos_architecture",
                Duration.ofSeconds(5), Duration.ofMinutes(5), true);
        DocFreshnessService inert = new DocFreshnessService(store, unconfigured, col -> {
            throw new AssertionError("ne doit pas être appelé sans URL");
        }, FIXED);
        assertThat(inert.check()).isEmpty();

        DocFreshnessProperties active = new DocFreshnessProperties(true, "http://spectra:8080", "",
                "argos_architecture", Duration.ofSeconds(5), Duration.ofMinutes(5), true);
        DocFreshnessService failing = new DocFreshnessService(store, active, col -> {
            throw new IOException("connection refused");
        }, FIXED);
        List<ComponentFreshness> reports = failing.check();
        assertThat(reports).singleElement().satisfies(r -> {
            assertThat(r.status()).isEqualTo(FreshnessStatus.UNKNOWN);
            assertThat(r.detail()).contains("Argos RAG indisponible");
        });
        assertThat(failing.investigationHint("order-service")).isEmpty();
    }

    private static ComponentFreshness byId(List<ComponentFreshness> list, String id) {
        return list.stream().filter(r -> r.componentId().equals(id)).findFirst().orElseThrow();
    }

    private static ReceivedManifest manifest(String componentId, String commit) {
        return new ReceivedManifest(componentId, "checkout", commit, "hash-" + commit, "1.0",
                ManifestStatus.PENDING, ManifestOrigin.API, "mem", null, NOW, NOW, "{}");
    }
}
