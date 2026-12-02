// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.SupervisionService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class A2aPhase2Test {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-11-28T19:00:00Z");

    @Test
    void metriques_micrometer_et_synthese_operateur() {
        var meterRegistry = new SimpleMeterRegistry();
        var metrics = new A2aMetrics(meterRegistry);
        var controller = new A2aMetricsController(metrics);

        metrics.recordClientCall("message/send", "ok", 45);
        metrics.recordClientCall("message/send", "error", 120);
        metrics.recordServerRequest("message/send", "ok", 30);
        metrics.recordServerRequest("message/stream", "error", 80);
        metrics.recordMission(A2aMissionPlan.Mode.PARALLEL, A2aMissionResult.Verdict.COMPLETE, 200);
        metrics.recordMission(A2aMissionPlan.Mode.SEQUENTIAL, A2aMissionResult.Verdict.PARTIAL, 150);

        A2aMetrics.Snapshot snap = controller.snapshot();
        assertThat(snap.clientCalls()).isEqualTo(2);
        assertThat(snap.clientErrors()).isEqualTo(1);
        assertThat(snap.serverRequests()).isEqualTo(2);
        assertThat(snap.serverErrors()).isEqualTo(1);
        assertThat(snap.missionsExecuted()).isEqualTo(2);
        assertThat(snap.missionsComplete()).isEqualTo(1);

        assertThat(meterRegistry.get("kex.a2a.client.calls").tag("outcome", "ok").counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("kex.a2a.server.requests").tag("method", "message/send").counter().count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("kex.a2a.missions.executed").tag("verdict", "complete").counter().count()).isEqualTo(1.0);
    }

    @Test
    void politique_capacite_refuse_non_approuve_et_impose_validation_sur_mutation() {
        var policy = new A2aCapabilityPolicy();
        var approved = new A2aAgentRecord("a1", "Agent 1", "", "https://a1.example.com",
                A2aAgentRecord.Origin.CONFIGURED, A2aAgentRecord.TrustLevel.APPROVED_EXTERNAL,
                true, true, Set.of("diagnose"), "", "1.0.1", null, NOW, "fp", NOW).toView("CLOSED");
        var untrusted = new A2aAgentRecord("a2", "Agent 2", "", "https://a2.example.com",
                A2aAgentRecord.Origin.DISCOVERED, A2aAgentRecord.TrustLevel.UNTRUSTED,
                false, false, Set.of(), "", "1.0.1", null, NOW, "fp", NOW).toView("CLOSED");
        var revoked = new A2aAgentRecord("a3", "Agent 3", "", "https://a3.example.com",
                A2aAgentRecord.Origin.CONFIGURED, A2aAgentRecord.TrustLevel.INTERNAL,
                true, false, Set.of("diagnose"), "", "1.0.1", null, NOW, "fp", NOW).toView("CLOSED");

        assertThat(policy.evaluate(null, "diagnose", false).action()).isEqualTo(A2aCapabilityPolicy.GovernanceAction.DENY);
        assertThat(policy.evaluate(untrusted, "diagnose", false).action()).isEqualTo(A2aCapabilityPolicy.GovernanceAction.DENY);
        assertThat(policy.evaluate(revoked, "diagnose", false).action()).isEqualTo(A2aCapabilityPolicy.GovernanceAction.DENY);
        assertThat(policy.evaluate(approved, "other-skill", false).action()).isEqualTo(A2aCapabilityPolicy.GovernanceAction.DENY);
        assertThat(policy.evaluate(approved, "diagnose", true).action()).isEqualTo(A2aCapabilityPolicy.GovernanceAction.REQUIRE_APPROVAL);
        assertThat(policy.evaluate(approved, "diagnose", false).action()).isEqualTo(A2aCapabilityPolicy.GovernanceAction.ALLOW_READ);
    }

    @Test
    void decouverte_gouvernee_enregistre_en_untrusted_et_bloque_ssrf_sans_interrompre_le_lot() throws Exception {
        HttpServer peer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String peerUrl = "http://127.0.0.1:" + peer.getAddress().getPort();
        A2aAgentCard card = new A2aAgentCard(
                "Peer Analytics", "Diagnostic Kafka", "1.0.1",
                List.of(new A2aAgentCard.InterfaceEndpoint(peerUrl + "/api/agent/a2a/v1", "JSONRPC", "1.0.1")),
                new A2aAgentCard.Capabilities(true, false),
                List.of(new A2aAgentCard.Skill("kex-diagnose", "Diagnostic", "Lecture seule")),
                false);
        peer.createContext("/.well-known/agent-card.json", ex -> replyJson(ex, card));
        peer.start();

        try {
            // Seul 127.0.0.1 est autorisé ici ; 169.254.169.254 reste bloqué par le validateur SSRF.
            var props = new A2aClientProperties("kex-a", Duration.ofSeconds(5), 65536, 2,
                    false, List.of("127.0.0.1"), ".kex/unused-discover.enc", "");
            var validator = new A2aEndpointValidator(props);
            var breakers = CircuitBreakerRegistry.ofDefaults();
            var client = new A2aHttpClient(props, validator, breakers, JSON, A2aMetrics.noop());
            var repo = new EncryptedA2aAgentStore(JSON, props);
            var registry = new A2aAgentRegistry(repo, client, validator, breakers, JSON, Clock.fixed(NOW, ZoneOffset.UTC));
            var supervision = mock(SupervisionService.class);
            var controller = new A2aRegistryController(registry, supervision);

            var report = controller.discover(
                    new A2aRegistryController.DiscoverAgentsRequest(List.of(
                            "http://169.254.169.254/latest/meta-data",
                            peerUrl)),
                    () -> "admin");

            assertThat(report.candidates()).hasSize(2);
            assertThat(report.candidates().get(0).status()).isEqualTo(A2aAgentRegistry.DiscoveryStatus.REJECTED);
            assertThat(report.candidates().get(1).status()).isEqualTo(A2aAgentRegistry.DiscoveryStatus.REGISTERED);
            String discoveredId = report.candidates().get(1).agentId();
            assertThat(discoveredId).matches("discovered-peer-analytics-[0-9a-f]{8}");

            A2aAgentRecord.A2aAgentView stored = registry.get(discoveredId);
            assertThat(stored.origin()).isEqualTo(A2aAgentRecord.Origin.DISCOVERED);
            assertThat(stored.trustLevel()).isEqualTo(A2aAgentRecord.TrustLevel.UNTRUSTED);
            assertThat(stored.approved()).isFalse();
            assertThat(stored.enabled()).isFalse();
            verify(supervision).auditAction(eq("admin"), eq("Découverte gouvernée d'agents A2A"), anyString());
        }
        finally {
            peer.stop(0);
        }
    }

    private static void replyJson(HttpExchange exchange, Object payload) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(payload);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
