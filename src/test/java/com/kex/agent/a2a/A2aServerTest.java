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
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentService;
import com.kex.agent.supervision.SupervisionService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class A2aServerTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-11-28T16:00:00Z");

    private static A2aServerController newController(String baseUrl, String selfId, int maxDepth,
                                                     AgentService agentService, SupervisionService supervision,
                                                     A2aServerTaskStore store) {
        var serverProps = new A2aServerProperties(true, "Kex-Instance-B",
                "Instance Argos Supervisor de diagnostic", baseUrl, 4096, 50, Set.of("kex_consumer_lag"));
        var clientProps = new A2aClientProperties(selfId, Duration.ofSeconds(10), 65536, maxDepth,
                true, List.of(), ".kex/unused.enc", "");
        var service = new A2aServerService(serverProps, clientProps, agentService, supervision,
                store, Clock.fixed(NOW, ZoneOffset.UTC));
        return new A2aServerController(service, serverProps);
    }

    @Test
    void publie_agent_card_v1_0_1_execute_en_lecture_seule_et_isole_les_locataires() throws Exception {
        var agentService = mock(AgentService.class);
        var supervision = mock(SupervisionService.class);
        var store = A2aServerTaskStore.inMemory(10);
        when(agentService.askReadOnly(eq("team-a"), anyString(), eq("Quel est le lag ?"), eq(Set.of("kex_consumer_lag"))))
                .thenReturn(new AgentAnswer("conv-1", "Lag mesuré : 420 messages.", List.of(), null, "stop"));

        var controller = newController("https://kex-b.example.com", "kex-b", 2, agentService, supervision, store);
        A2aAgentCard card = controller.agentCard().getBody();
        assertThat(card.name()).isEqualTo("Kex-Instance-B");
        assertThat(card.protocolVersion()).isEqualTo("1.0");
        assertThat(card.jsonRpcEndpoint().toString()).isEqualTo("https://kex-b.example.com/api/agent/a2a/v1");
        assertThat(card.capabilities().streaming()).isTrue();
        assertThat(card.capabilities().pushNotifications()).isFalse();

        Principal tenantA = () -> "team-a";
        Principal tenantB = () -> "team-b";

        String sendReq = """
                {"jsonrpc":"2.0","id":"req-1","method":"message/send",
                 "params":{"message":{"role":"ROLE_USER","parts":[{"text":"Quel est le lag ?"}]}}}""";
        Map<String, Object> sendResp = controller.call(sendReq, "1", "2", "kex-a,kex-b", tenantA);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) sendResp.get("result");
        @SuppressWarnings("unchecked")
        Map<String, Object> task = (Map<String, Object>) result.get("task");
        String taskId = (String) task.get("id");
        assertThat(taskId).isNotBlank();

        // Tenant A retrouve sa tâche.
        String getReq = "{\"jsonrpc\":\"2.0\",\"id\":\"req-2\",\"method\":\"tasks/get\",\"params\":{\"id\":\"" + taskId + "\"}}";
        Map<String, Object> getA = controller.call(getReq, null, null, null, tenantA);
        assertThat(getA).containsKey("result").doesNotContainKey("error");

        // Tenant B ne voit pas la tâche de Tenant A.
        Map<String, Object> getB = controller.call(getReq, null, null, null, tenantB);
        assertThat(getB).containsKey("error");
        @SuppressWarnings("unchecked")
        Map<String, Object> errB = (Map<String, Object>) getB.get("error");
        assertThat(errB.get("code")).isEqualTo(-32001);

        verify(agentService).askReadOnly(eq("team-a"), anyString(), eq("Quel est le lag ?"), eq(Set.of("kex_consumer_lag")));
    }

    @Test
    void bloque_boucle_profondeur_json_invalide_methode_inconnue_et_masque_erreur_interne() {
        var agentService = mock(AgentService.class);
        var supervision = mock(SupervisionService.class);
        var store = A2aServerTaskStore.inMemory(10);
        var controller = newController("http://localhost:8081", "kex-b", 1, agentService, supervision, store);
        Principal actor = () -> "ops";

        String validSend = """
                {"jsonrpc":"2.0","id":"1","method":"message/send",
                 "params":{"message":{"role":"ROLE_USER","parts":[{"text":"ping"}]}}}""";

        // Boucle : kex-b apparaît déjà avant le dernier maillon.
        Map<String, Object> loop = controller.call(validSend, "1", "2", "kex-b,kex-a,kex-b", actor);
        assertThat(((Map<?, ?>) loop.get("error")).get("code")).isEqualTo(A2aServerController.DELEGATION_REFUSED);

        // Profondeur dépassée : hopCount=2 > maxDepth=1.
        Map<String, Object> deep = controller.call(validSend, "2", "2", "kex-a,kex-c,kex-b", actor);
        assertThat(((Map<?, ?>) deep.get("error")).get("code")).isEqualTo(A2aServerController.DELEGATION_REFUSED);
        verify(agentService, never()).askReadOnly(anyString(), anyString(), anyString(), any());

        // Erreurs JSON-RPC normatives.
        assertThat(((Map<?, ?>) controller.call("{bad", null, null, null, actor).get("error")).get("code")).isEqualTo(-32700);
        assertThat(((Map<?, ?>) controller.call("", null, null, null, actor).get("error")).get("code")).isEqualTo(-32600);
        assertThat(((Map<?, ?>) controller.call("x".repeat(5000), null, null, null, actor).get("error")).get("code")).isEqualTo(-32600);
        assertThat(((Map<?, ?>) controller.call("{\"jsonrpc\":\"2.0\",\"id\":\"2\",\"method\":\"unknown\"}",
                null, null, null, actor).get("error")).get("code")).isEqualTo(-32601);

        // Panne interne : renvoie TASK_STATE_FAILED sans fuiter le détail d'exception.
        when(agentService.askReadOnly(anyString(), anyString(), anyString(), any()))
                .thenThrow(new IllegalStateException("secret-upstream-stack"));
        Map<String, Object> failedResp = controller.call(validSend, "1", "1", "kex-a,kex-b", actor);
        assertThat(failedResp.toString()).contains("TASK_STATE_FAILED").doesNotContain("secret-upstream-stack");
    }

    @Test
    void demonstration_p0_deux_instances_kex_client_vers_serveur_bout_en_bout() throws Exception {
        // Instance B (serveur A2A)
        var agentServiceB = mock(AgentService.class);
        var supervisionB = mock(SupervisionService.class);
        var storeB = A2aServerTaskStore.inMemory(20);
        when(agentServiceB.askReadOnly(anyString(), anyString(), eq("Vérifie la tendance de lag sur orders"), any()))
                .thenReturn(new AgentAnswer("conv-b", "Lag stable à 120 messages sur orders.", List.of(), null, "stop"));

        HttpServer httpB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String baseUrlB = "http://127.0.0.1:" + httpB.getAddress().getPort();
        var controllerB = newController(baseUrlB, "kex-b", 2, agentServiceB, supervisionB, storeB);

        httpB.createContext("/.well-known/agent-card.json", ex -> replyJson(ex, controllerB.agentCard().getBody()));
        httpB.createContext("/api/agent/a2a/v1", ex -> {
            String raw = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var headers = ex.getRequestHeaders();
            Map<String, Object> out = controllerB.call(raw,
                    headers.getFirst(A2aDelegationContext.HEADER_HOP_COUNT),
                    headers.getFirst(A2aDelegationContext.HEADER_MAX_DEPTH),
                    headers.getFirst(A2aDelegationContext.HEADER_VISITED),
                    () -> "kex-a-service");
            replyJson(ex, out);
        });
        httpB.start();

        try {
            // Instance A (client A2A + registre)
            var propsA = new A2aClientProperties("kex-a", Duration.ofSeconds(5), 65536, 2,
                    true, List.of(), ".kex/unused-a.enc", "");
            var validatorA = new A2aEndpointValidator(propsA);
            var breakersA = CircuitBreakerRegistry.ofDefaults();
            var clientA = new A2aHttpClient(propsA, validatorA, breakersA, JSON);
            var repoA = new EncryptedA2aAgentStore(JSON, propsA);
            var registryA = new A2aAgentRegistry(repoA, clientA, validatorA, breakersA, JSON,
                    Clock.fixed(NOW, ZoneOffset.UTC));

            registryA.register("kex-b", null, null, baseUrlB, A2aAgentRecord.Origin.CONFIGURED, "token-a-to-b");
            var refreshed = registryA.refreshCard("kex-b");
            assertThat(refreshed.name()).isEqualTo("Kex-Instance-B");
            assertThat(refreshed.protocolVersion()).isEqualTo("1.0");

            registryA.approve("kex-b", A2aAgentRecord.TrustLevel.INTERNAL, Set.of("kex-diagnose"));

            A2aTask result = registryA.sendMessage("kex-b", "Vérifie la tendance de lag sur orders", "ctx-demo", null);
            assertThat(result.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
            assertThat(result.wrappedUntrustedContent())
                    .startsWith("<tool_result tool=\"a2a:kex-b\" trust=\"untrusted\">")
                    .contains("Lag stable à 120 messages sur orders.");

            A2aTask fetched = registryA.getTask("kex-b", result.id());
            assertThat(fetched.id()).isEqualTo(result.id());
            assertThat(fetched.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
        }
        finally {
            httpB.stop(0);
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
