// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.CycleLock;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DocFreshnessServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ReceivedManifest manifest(String componentId, String commit) {
        return new ReceivedManifest(componentId, "shop", commit, "sha256:00", "1.0.0",
                ManifestStatus.PENDING, ManifestOrigin.API, null, null, NOW, NOW, "{}");
    }

    @Test
    void classe_fresh_stale_et_missing_et_expose_les_jauges_prometheus() throws Exception {
        AtomicInteger status = new AtomicInteger(200);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/sources/argos-freshness", exchange -> {
            assertThat(exchange.getRequestHeaders().getFirst("X-API-Key")).isEqualTo("rag-secret");
            assertThat(exchange.getRequestURI().getQuery()).isEqualTo("collection=argos_architecture");
            byte[] payload = """
                    [
                      {"componentId":"order-service","collection":"argos_architecture","latestCommitSha":"aaa111","docTypes":["DEX","DAT"],"documentCount":2},
                      {"componentId":"billing-service","collection":"argos_architecture","latestCommitSha":"old999","docTypes":["DEX"],"documentCount":1},
                      {"componentId":"empty-service","collection":"argos_architecture","latestCommitSha":"ccc333","docTypes":[],"documentCount":0}
                    ]
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ManifestStore store = mock(ManifestStore.class);
            when(store.current()).thenReturn(List.of(
                    manifest("order-service", "aaa111"),
                    manifest("billing-service", "bbb222"),
                    manifest("empty-service", "ccc333"),
                    manifest("new-service", "ddd444")));

            DocFreshnessProperties props = new DocFreshnessProperties(
                    true, baseUrl, "rag-secret", "argos_architecture", Duration.ofSeconds(5), Duration.ofMinutes(2));
            DocFreshnessConfig config = new DocFreshnessConfig();
            DocFreshnessService service = config.docFreshnessService(store, props, MAPPER, CLOCK);
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            config.argosDocFreshnessMetrics(service).bindTo(registry);

            List<DocFreshnessReading> readings = service.check();
            assertThat(readings).extracting(DocFreshnessReading::componentId, DocFreshnessReading::status)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("order-service", DocFreshnessReading.Status.FRESH),
                            org.assertj.core.groups.Tuple.tuple("billing-service", DocFreshnessReading.Status.STALE),
                            org.assertj.core.groups.Tuple.tuple("empty-service", DocFreshnessReading.Status.MISSING),
                            org.assertj.core.groups.Tuple.tuple("new-service", DocFreshnessReading.Status.MISSING));

            assertThat(registry.get("kex.argos.doc.freshness.components").tag("status", "FRESH").gauge().value()).isEqualTo(1.0);
            assertThat(registry.get("kex.argos.doc.freshness.components").tag("status", "STALE").gauge().value()).isEqualTo(1.0);
            assertThat(registry.get("kex.argos.doc.freshness.components").tag("status", "MISSING").gauge().value()).isEqualTo(2.0);
            assertThat(registry.get("kex.argos.doc.freshness.components").tag("status", "UNKNOWN").gauge().value()).isEqualTo(0.0);

            // Si Argos RAG passe en erreur 503, chaque composant devient UNKNOWN (jamais MISSING ni FRESH).
            status.set(503);
            List<DocFreshnessReading> degraded = service.check();
            assertThat(degraded).allSatisfy(r -> assertThat(r.status()).isEqualTo(DocFreshnessReading.Status.UNKNOWN));
            assertThat(registry.get("kex.argos.doc.freshness.components").tag("status", "UNKNOWN").gauge().value()).isEqualTo(4.0);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rend_unknown_si_url_absente_ou_invalide_et_vide_sans_manifestes() {
        ManifestStore store = mock(ManifestStore.class);
        when(store.current()).thenReturn(List.of());
        DocFreshnessClient emptyClient = new DocFreshnessClient(
                new DocFreshnessProperties(true, "", "", "", Duration.ofSeconds(2), Duration.ofMinutes(1)), MAPPER);
        DocFreshnessService service = new DocFreshnessService(store, emptyClient, CLOCK);

        assertThat(service.check()).isEmpty();
        assertThat(emptyClient.fetch()).isEqualTo(Optional.empty());

        DocFreshnessClient badUrl = new DocFreshnessClient(
                new DocFreshnessProperties(true, "ht tp://invalide", "", "c", Duration.ofSeconds(2), Duration.ofMinutes(1)),
                MAPPER);
        assertThat(badUrl.fetch()).isEmpty();
    }

    @Test
    void le_planificateur_passe_par_un_verrou_et_le_libere_meme_sur_erreur() {
        DocFreshnessService service = mock(DocFreshnessService.class);
        when(service.check()).thenThrow(new IllegalStateException("panne"));
        AtomicInteger acquired = new AtomicInteger();
        AtomicInteger released = new AtomicInteger();
        CycleLock lock = new CycleLock() {
            @Override
            public boolean acquire() {
                return acquired.incrementAndGet() == 1;
            }

            @Override
            public void release() {
                released.incrementAndGet();
            }
        };
        DocFreshnessScheduler scheduler = new DocFreshnessScheduler(service, lock);

        scheduler.tick();
        scheduler.tick();

        assertThat(acquired.get()).isEqualTo(2);
        assertThat(released.get()).isEqualTo(1);
    }

    @Test
    void le_controleur_expose_le_dernier_releve_et_force_un_controle() {
        DocFreshnessService service = mock(DocFreshnessService.class);
        DocFreshnessReading reading = new DocFreshnessReading("order-service", "aaa", "aaa",
                List.of("DEX"), 1, DocFreshnessReading.Status.FRESH, NOW, null);
        when(service.readings()).thenReturn(List.of(reading));
        when(service.check()).thenReturn(List.of(reading));
        DocFreshnessController controller = new DocFreshnessController(service);

        assertThat(controller.readings()).containsExactly(reading);
        assertThat(controller.check()).containsExactly(reading);
    }

    @Test
    void fournit_un_avertissement_d_investigation_pour_stale_et_missing_et_gere_les_sha_courts() throws Exception {
        assertThat(DocFreshnessService.commitsMatch("abc1234567890", "abc1234")).isTrue();
        assertThat(DocFreshnessService.commitsMatch("abc1234", "ABC1234567890")).isTrue();
        assertThat(DocFreshnessService.commitsMatch("abc123", "abc1234567")).isFalse();
        assertThat(DocFreshnessService.commitsMatch("", "abc1234")).isFalse();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/sources/argos-freshness", exchange -> {
            byte[] payload = """
                    [
                      {"componentId":"fresh-svc","collection":"argos_architecture","latestCommitSha":"abc1234","docTypes":["DEX"],"documentCount":1},
                      {"componentId":"stale-svc","collection":"argos_architecture","latestCommitSha":"old9999","docTypes":["DEX"],"documentCount":1}
                    ]
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(payload);
            }
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ManifestStore store = mock(ManifestStore.class);
            when(store.current()).thenReturn(List.of(
                    manifest("fresh-svc", "abc1234567890"),
                    manifest("stale-svc", "new1111"),
                    manifest("missing-svc", "ddd4444")));
            DocFreshnessProperties props = new DocFreshnessProperties(
                    true, baseUrl, "", "argos_architecture", Duration.ofSeconds(5), Duration.ofMinutes(2));
            DocFreshnessService service = new DocFreshnessConfig().docFreshnessService(store, props, MAPPER, CLOCK);
            service.check();

            assertThat(service.investigationHint("fresh-svc")).isEmpty();
            assertThat(service.investigationHint("unknown-svc")).isEmpty();
            assertThat(service.investigationHint("stale-svc")).contains("STALE").contains("old9999").contains("new1111");
            assertThat(service.investigationHint("missing-svc")).contains("MISSING");
        } finally {
            server.stop(0);
        }
    }
}
