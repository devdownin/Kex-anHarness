// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.supervision.SupervisionService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class A2aStreamingTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-11-28T18:00:00Z");

    private static A2aServerController newServerController(String baseUrl, String selfId, int maxDepth,
                                                           AgentService agentService, SupervisionService supervision,
                                                           A2aServerTaskStore store) {
        var serverProps = new A2aServerProperties(true, "Kex-Stream-B",
                "Instance Argos Supervisor SSE", baseUrl, 4096, 50, Set.of("kex_consumer_lag"));
        var clientProps = new A2aClientProperties(selfId, Duration.ofSeconds(10), 65536, maxDepth,
                true, List.of(), ".kex/unused.enc", "");
        var service = new A2aServerService(serverProps, clientProps, agentService, supervision,
                store, Clock.fixed(NOW, ZoneOffset.UTC));
        return new A2aServerController(service, serverProps);
    }

    @Test
    void flux_sse_message_stream_bout_en_bout_et_resubscribe_isole_par_locataire() throws Exception {
        var agentServiceB = mock(AgentService.class);
        var supervisionB = mock(SupervisionService.class);
        var storeB = A2aServerTaskStore.inMemory(20);
        when(agentServiceB.streamReadOnly(eq("team-a"), anyString(), eq("Analyse le lag sur orders"), eq(Set.of("kex_consumer_lag"))))
                .thenReturn(new AgentStream("conv-stream-1", Flux.just(
                        new AgentEvent.Token("Lag "),
                        new AgentEvent.Token("mesuré : 42."))));

        HttpServer httpB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String baseUrlB = "http://127.0.0.1:" + httpB.getAddress().getPort();
        var controllerB = newServerController(baseUrlB, "kex-b", 2, agentServiceB, supervisionB, storeB);

        httpB.createContext("/.well-known/agent-card.json", ex -> replyJson(ex, controllerB.agentCard().getBody()));
        httpB.createContext("/api/agent/a2a/v1/stream", ex -> {
            String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var headers = ex.getRequestHeaders();
            List<ServerSentEvent<String>> events = controllerB.jsonRpcStream(raw,
                    headers.getFirst(A2aDelegationContext.HEADER_HOP_COUNT),
                    headers.getFirst(A2aDelegationContext.HEADER_MAX_DEPTH),
                    headers.getFirst(A2aDelegationContext.HEADER_VISITED),
                    () -> "team-a").collectList().block();
            StringBuilder sse = new StringBuilder();
            for (ServerSentEvent<String> ev : events) {
                if (ev.event() != null) sse.append("event: ").append(ev.event()).append('\n');
                sse.append("data: ").append(ev.data()).append("\n\n");
            }
            byte[] bytes = sse.toString().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        });
        httpB.start();

        try {
            var propsA = new A2aClientProperties("kex-a", Duration.ofSeconds(5), 65536, 2,
                    true, List.of(), ".kex/unused-stream-a.enc", "");
            var validatorA = new A2aEndpointValidator(propsA);
            var breakersA = CircuitBreakerRegistry.ofDefaults();
            var clientA = new A2aHttpClient(propsA, validatorA, breakersA, JSON);

            A2aAgentCard card = clientA.fetchAgentCard(java.net.URI.create(baseUrlB), "token-b");
            assertThat(card.capabilities().streaming()).isTrue();

            A2aAgentRecord record = new A2aAgentRecord(
                    "kex-b", "Kex-Stream-B", "", baseUrlB,
                    A2aAgentRecord.Origin.CONFIGURED, A2aAgentRecord.TrustLevel.INTERNAL,
                    true, true, Set.of("kex-diagnose"), "token-b", "1.0.1", card, NOW, "fp", NOW);

            List<A2aStreamEvent> received = new ArrayList<>();
            A2aTask result = clientA.streamMessage(record, "Analyse le lag sur orders", "ctx-sse", null, received::add);

            assertThat(result.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
            assertThat(result.statusMessage()).isEqualTo("Lag mesuré : 42.");
            assertThat(result.artifacts()).hasSize(1);
            assertThat(received).hasSize(4); // WORKING start + 2 chunks + COMPLETED
            assertThat(received.getFirst().state()).isEqualTo(A2aTaskState.TASK_STATE_WORKING);
            assertThat(received.getLast().terminal()).isTrue();
            assertThat(received.getLast().state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);

            // tasks/resubscribe : team-a retrouve sa tâche, team-b reçoit -32001.
            String resub = "{\"jsonrpc\":\"2.0\",\"id\":\"r1\",\"method\":\"tasks/resubscribe\",\"params\":{\"id\":\"" + result.id() + "\"}}";
            List<ServerSentEvent<String>> resubA = controllerB.jsonRpcStream(resub, null, null, null, () -> "team-a")
                    .collectList().block();
            assertThat(resubA).hasSize(1);
            assertThat(resubA.getFirst().data()).contains("TASK_STATE_COMPLETED").contains("Lag mesuré : 42.");

            List<ServerSentEvent<String>> resubB = controllerB.jsonRpcStream(resub, null, null, null, () -> "team-b")
                    .collectList().block();
            assertThat(resubB).hasSize(1);
            assertThat(resubB.getFirst().event()).isEqualTo("error");
            assertThat(resubB.getFirst().data()).contains("-32001");

            verify(supervisionB).auditAction(eq("team-a"), eq("Tâche A2A exécutée (message/stream)"), anyString());
        }
        finally {
            httpB.stop(0);
        }
    }

    @Test
    void repli_vers_message_send_si_le_pair_ne_supporte_pas_le_streaming() throws Exception {
        var agentServiceB = mock(AgentService.class);
        var supervisionB = mock(SupervisionService.class);
        var storeB = A2aServerTaskStore.inMemory(10);
        when(agentServiceB.askReadOnly(anyString(), anyString(), eq("Ping"), any()))
                .thenReturn(new AgentAnswer("conv-1", "Pong", List.of(), null, "stop"));

        HttpServer httpB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String baseUrlB = "http://127.0.0.1:" + httpB.getAddress().getPort();
        var controllerB = newServerController(baseUrlB, "kex-b", 2, agentServiceB, supervisionB, storeB);

        httpB.createContext("/api/agent/a2a/v1", ex -> {
            String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (raw.contains("SendStreamingMessage")) {
                // Un pair sans flux : il ne connaît pas la méthode.
                replyJson(ex, Map.of("jsonrpc", "2.0", "id", "x",
                        "error", Map.of("code", -32601, "message", "Method not found")));
                return;
            }
            replyJson(ex, controllerB.call(raw, null, null, null, () -> "team-a"));
        });
        // /stream renvoie 404 : le client doit retomber proprement sur SendMessage.
        httpB.createContext("/api/agent/a2a/v1/stream", ex -> {
            ex.sendResponseHeaders(404, -1);
            ex.close();
        });
        httpB.start();

        try {
            var propsA = new A2aClientProperties("kex-a", Duration.ofSeconds(5), 65536, 2,
                    true, List.of(), ".kex/unused-fallback.enc", "");
            var validatorA = new A2aEndpointValidator(propsA);
            var clientA = new A2aHttpClient(propsA, validatorA, CircuitBreakerRegistry.ofDefaults(), JSON);
            A2aAgentCard card = new A2aAgentCard("Legacy", "", "1.0.1",
                    List.of(new A2aAgentCard.InterfaceEndpoint(baseUrlB + "/api/agent/a2a/v1", "JSONRPC", "1.0.1")),
                    new A2aAgentCard.Capabilities(true, false), List.of(), false);
            A2aAgentRecord record = new A2aAgentRecord("legacy", "Legacy", "", baseUrlB,
                    A2aAgentRecord.Origin.CONFIGURED, A2aAgentRecord.TrustLevel.APPROVED_EXTERNAL,
                    true, true, Set.of(), "", "1.0.1", card, NOW, "fp", NOW);

            List<A2aStreamEvent> events = new ArrayList<>();
            A2aTask task = clientA.streamMessage(record, "Ping", null, null, events::add);
            assertThat(task.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
            assertThat(task.statusMessage()).isEqualTo("Pong");
            assertThat(events).hasSize(1);
            assertThat(events.getFirst().terminal()).isTrue();
        }
        finally {
            httpB.stop(0);
        }
    }

    @Test
    void controles_p0_sse_boucle_erreur_masquee_et_json_invalide() {
        var agentService = mock(AgentService.class);
        var supervision = mock(SupervisionService.class);
        var store = A2aServerTaskStore.inMemory(10);
        var controller = newServerController("http://localhost:8081", "kex-b", 1, agentService, supervision, store);
        Principal actor = () -> "ops";

        String req = """
                {"jsonrpc":"2.0","id":"s1","method":"message/stream",
                 "params":{"message":{"role":"ROLE_USER","parts":[{"text":"ping"}]}}}""";

        // Boucle détectée -> erreur JSON-RPC -32002.
        var loopEvents = controller.jsonRpcStream(req, "1", "2", "kex-b,kex-a,kex-b", actor).collectList().block();
        assertThat(loopEvents).hasSize(1);
        assertThat(loopEvents.getFirst().event()).isEqualTo("error");
        assertThat(loopEvents.getFirst().data()).contains(String.valueOf(A2aServerController.DELEGATION_REFUSED));

        // JSON invalide, vide, méthode inconnue.
        assertThat(controller.jsonRpcStream("{bad", null, null, null, actor).blockFirst().data()).contains("-32700");
        assertThat(controller.jsonRpcStream("", null, null, null, actor).blockFirst().data()).contains("-32600");
        assertThat(controller.jsonRpcStream("{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"method\":\"unknown\"}",
                null, null, null, actor).blockFirst().data()).contains("-32601");

        // Erreur interne dans le flux : masquée, état TASK_STATE_FAILED.
        when(agentService.streamReadOnly(anyString(), anyString(), anyString(), any()))
                .thenReturn(new AgentStream("c-err", Flux.error(new IllegalStateException("secret-stack-trace"))));
        var errEvents = controller.jsonRpcStream(req, "1", "1", "kex-a,kex-b", actor).collectList().block();
        assertThat(errEvents).hasSize(2);
        assertThat(errEvents.getLast().data()).contains("TASK_STATE_FAILED").doesNotContain("secret-stack-trace");
    }

    @Test
    void flux_sse_orchestration_mission_emet_branch_start_branch_done_et_mission_done() {
        var mcp = mock(McpToolCatalog.class);
        var registry = mock(A2aAgentRegistry.class);
        var lifecycle = mock(A2aTaskLifecycleService.class);
        var supervision = mock(SupervisionService.class);
        when(mcp.call(eq("kafka"), eq("consumer_lag"), anyMap()))
                .thenReturn(new McpToolResult("kafka", "consumer_lag", false, List.of("lag=15"), null));

        var props = new A2aClientProperties("kex-a", Duration.ofSeconds(5), 65536, 2,
                true, List.of(), ".kex/unused.enc", "");
        var orchestrator = new A2aMissionOrchestrator(mcp, registry, lifecycle, props, supervision,
                Clock.fixed(NOW, ZoneOffset.UTC));
        var controller = new A2aMissionController(orchestrator);

        var request = new A2aMissionController.ExecuteMissionRequest(
                "Contrôler le lag",
                A2aMissionPlan.Mode.SEQUENTIAL,
                List.of(new A2aMissionController.StepInput(
                        "step-1", A2aMissionPlan.StepKind.MCP_TOOL, "kafka", "consumer_lag",
                        Map.of("group", "orders"), "", true, 30L)));

        List<ServerSentEvent<Object>> events = controller.stream(request, () -> "ops").collectList().block();
        assertThat(events).extracting(ServerSentEvent::event)
                .containsExactly("branch-start", "branch-done", "mission-done");
        A2aMissionResult finalResult = (A2aMissionResult) events.getLast().data();
        assertThat(finalResult.verdict()).isEqualTo(A2aMissionResult.Verdict.COMPLETE);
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
