// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import com.kex.agent.supervision.SupervisionService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

/**
 * Conformité au binding JSON-RPC d'A2A v1.0 (spécification et {@code a2a.proto} de la version
 * 1.0.1) : noms de méthode, flux SSE sur le même point d'entrée, forme des {@code StreamResponse},
 * codes d'erreur, en-tête {@code A2A-Version}, carte publiée. Côté client : la même chose, lue.
 */
class A2aSpecV1Test {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-12-02T11:00:00Z");

    private final AgentService agent = mock(AgentService.class);
    private A2aServerTaskStore store;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        store = A2aServerTaskStore.inMemory(20);
        var serverProps = new A2aServerProperties(true, "Argos Supervisor", "Diagnostic Kafka", "https://kex.example.com", 65536, 50,
                Set.of());
        var clientProps = new A2aClientProperties("kex-b", Duration.ofSeconds(10), 65536, 2, true, List.of(),
                ".kex/unused.enc", "");
        var service = new A2aServerService(serverProps, clientProps, agent, mock(SupervisionService.class), store,
                Clock.fixed(NOW, ZoneOffset.UTC), A2aMetrics.noop(), "0.44.0");
        mvc = MockMvcBuilders.standaloneSetup(new A2aServerController(service, serverProps)).build();
    }

    private static String send(String method, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":\"r1\",\"method\":\"" + method + "\",\"params\":" + params + "}";
    }

    private static final String MESSAGE = """
            {"message":{"messageId":"m-1","role":"ROLE_USER","parts":[{"text":"Quel est le lag ?"}]}}""";

    private JsonNode rpc(String body, String version) throws Exception {
        var request = post("/api/agent/a2a/v1").contentType(MediaType.APPLICATION_JSON).content(body)
                .principal(() -> "team-a");
        if (version != null) request.header("A2A-Version", version);
        MvcResult started = mvc.perform(request).andReturn();
        MvcResult done = started.getRequest().isAsyncStarted() ? mvc.perform(asyncDispatch(started)).andReturn() : started;
        assertThat(done.getResponse().getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        return JSON.readTree(done.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static int errorCode(JsonNode response) {
        return response.path("error").path("code").asInt();
    }

    @Test
    void send_message_rend_une_tache_aux_champs_v1() throws Exception {
        when(agent.askReadOnly(anyString(), anyString(), anyString(), any()))
                .thenReturn(new AgentAnswer("ctx-1", "Lag : 420", List.of(), null, "stop"));

        JsonNode task = rpc(send("SendMessage", MESSAGE), "1.0").path("result").path("task");

        assertThat(task.path("status").path("state").asText()).isEqualTo("TASK_STATE_COMPLETED");
        JsonNode message = task.path("status").path("message");
        assertThat(message.path("role").asText()).isEqualTo("ROLE_AGENT");
        assertThat(message.path("messageId").asText()).isNotBlank();
        JsonNode artifact = task.path("artifacts").path(0);
        // Le type porte sur la partie (Part.media_type) ; Artifact n'a pas de champ mediaType en v1.0.
        assertThat(artifact.has("mediaType")).isFalse();
        assertThat(artifact.path("parts").path(0).path("mediaType").asText()).isEqualTo("text/markdown");
        assertThat(artifact.path("parts").path(0).path("text").asText()).isEqualTo("Lag : 420");
    }

    @Test
    void send_streaming_message_repond_en_sse_au_meme_point_d_entree() throws Exception {
        when(agent.streamReadOnly(anyString(), anyString(), anyString(), any()))
                .thenReturn(new AgentStream("ctx-1", Flux.just(new AgentEvent.Token("Lag "), new AgentEvent.Token("420"))));

        MvcResult started = mvc.perform(post("/api/agent/a2a/v1").contentType(MediaType.APPLICATION_JSON)
                        .header("A2A-Version", "1.0").principal(() -> "team-a")
                        .content(send("SendStreamingMessage", MESSAGE)))
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult done = mvc.perform(asyncDispatch(started)).andReturn();

        assertThat(done.getResponse().getContentType()).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
        List<JsonNode> events = new ArrayList<>();
        for (String line : done.getResponse().getContentAsString(StandardCharsets.UTF_8).split("\n")) {
            if (line.startsWith("data:")) events.add(JSON.readTree(line.substring(5)));
        }
        assertThat(events).hasSize(4);
        assertThat(events).allSatisfy(event -> {
            assertThat(event.path("jsonrpc").asText()).isEqualTo("2.0");
            assertThat(event.path("id").asText()).isEqualTo("r1");
        });
        JsonNode first = events.getFirst().path("result");
        assertThat(first.has("task")).isTrue();
        assertThat(first.path("task").path("status").path("state").asText()).isEqualTo("TASK_STATE_WORKING");
        String taskId = first.path("task").path("id").asText();

        JsonNode chunk = events.get(1).path("result").path("artifactUpdate");
        assertThat(chunk.path("taskId").asText()).isEqualTo(taskId);
        assertThat(chunk.path("contextId").asText()).isEqualTo("ctx-1");
        assertThat(chunk.path("artifact").path("parts").path(0).path("text").asText()).isEqualTo("Lag ");
        assertThat(chunk.path("append").asBoolean()).isFalse();
        assertThat(events.get(2).path("result").path("artifactUpdate").path("append").asBoolean()).isTrue();

        JsonNode last = events.getLast().path("result").path("statusUpdate");
        assertThat(last.path("status").path("state").asText()).isEqualTo("TASK_STATE_COMPLETED");
        // Plus de champ final en v1.0 : l'état terminal clôt le flux.
        assertThat(last.has("final")).isFalse();
    }

    @Test
    void une_version_nommee_autre_que_1_0_est_refusee() throws Exception {
        assertThat(errorCode(rpc(send("GetTask", "{\"id\":\"x\"}"), "0.3"))).isEqualTo(-32009);
        assertThat(errorCode(rpc(send("GetTask", "{\"id\":\"x\"}"), "2.0"))).isEqualTo(-32009);
        // Patch ignoré, en-tête absent toléré : la tâche est simplement introuvable.
        assertThat(errorCode(rpc(send("GetTask", "{\"id\":\"x\"}"), "1.0.1"))).isEqualTo(-32001);
        assertThat(errorCode(rpc(send("GetTask", "{\"id\":\"x\"}"), null))).isEqualTo(-32001);
    }

    @Test
    void un_send_message_que_ce_serveur_ne_peut_honorer_est_refuse_avec_le_bon_code() throws Exception {
        assertThat(errorCode(rpc(send("SendMessage", """
                {"message":{"role":"ROLE_USER","parts":[{"text":"x"}]}}"""), "1.0"))).isEqualTo(-32602);
        assertThat(errorCode(rpc(send("SendMessage", """
                {"message":{"messageId":"m","role":"ROLE_AGENT","parts":[{"text":"x"}]}}"""), "1.0"))).isEqualTo(-32602);
        assertThat(errorCode(rpc(send("SendMessage", """
                {"message":{"messageId":"m","role":"ROLE_USER","parts":[{"data":{"lag":1}}]}}"""), "1.0")))
                .isEqualTo(-32005);
        assertThat(errorCode(rpc(send("SendMessage", """
                {"message":{"messageId":"m","role":"ROLE_USER","parts":[{"text":"x"}]},
                 "configuration":{"returnImmediately":true}}"""), "1.0"))).isEqualTo(-32004);
        assertThat(errorCode(rpc(send("SendMessage", """
                {"message":{"messageId":"m","role":"ROLE_USER","parts":[{"text":"x"}]},
                 "configuration":{"acceptedOutputModes":["image/png"]}}"""), "1.0"))).isEqualTo(-32005);
    }

    @Test
    void les_codes_d_erreur_suivent_la_table_5_4() throws Exception {
        store.create("team-a", new A2aTask("done", "ctx", A2aTaskState.TASK_STATE_COMPLETED, "ok", List.of(),
                NOW.toString(), "kex-b"));

        assertThat(errorCode(rpc(send("CancelTask", "{\"id\":\"done\"}"), "1.0"))).isEqualTo(-32002);
        assertThat(errorCode(rpc(send("SubscribeToTask", "{\"id\":\"done\"}"), "1.0"))).isEqualTo(-32004);
        assertThat(errorCode(rpc(send("GetTask", "{\"id\":\"absente\"}"), "1.0"))).isEqualTo(-32001);
        assertThat(errorCode(rpc(send("ListTasks", "{}"), "1.0"))).isEqualTo(-32004);
        assertThat(errorCode(rpc(send("GetExtendedAgentCard", "{}"), "1.0"))).isEqualTo(-32007);
        assertThat(errorCode(rpc(send("CreateTaskPushNotificationConfig", "{}"), "1.0"))).isEqualTo(-32003);
        assertThat(errorCode(rpc(send("Inconnue", "{}"), "1.0"))).isEqualTo(-32601);
        // Les anciens noms restent servis pour les clients Kex antérieurs.
        assertThat(rpc(send("tasks/get", "{\"id\":\"done\"}"), null).path("result").path("id").asText()).isEqualTo("done");
    }

    @Test
    void la_carte_publiee_porte_les_champs_requis_de_la_v1() throws Exception {
        MvcResult result = mvc.perform(get("/.well-known/agent-card.json")).andReturn();
        JsonNode card = JSON.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));

        assertThat(result.getResponse().getHeader("Cache-Control")).contains("max-age=300");
        assertThat(card.path("version").asText()).isEqualTo("0.44.0");
        JsonNode iface = card.path("supportedInterfaces").path(0);
        assertThat(iface.path("protocolBinding").asText()).isEqualTo("JSONRPC");
        assertThat(iface.path("protocolVersion").asText()).isEqualTo("1.0");
        assertThat(iface.path("url").asText()).isEqualTo("https://kex.example.com/api/agent/a2a/v1");
        assertThat(card.path("defaultInputModes").path(0).asText()).isEqualTo("text/plain");
        assertThat(card.path("defaultOutputModes").path(0).asText()).isEqualTo("text/markdown");
        assertThat(card.path("capabilities").path("streaming").asBoolean()).isTrue();
        assertThat(card.path("capabilities").has("extendedAgentCard")).isTrue();
        assertThat(card.has("supportsAuthenticatedExtendedCard")).isFalse();
        assertThat(card.path("securitySchemes").path("bearer").path("httpAuthSecurityScheme").path("scheme").asText())
                .isEqualTo("Bearer");
        assertThat(card.path("securityRequirements").path(0).path("schemes").has("bearer")).isTrue();
        assertThat(card.path("skills")).allSatisfy(skill -> assertThat(skill.path("tags").size()).isPositive());
    }

    // ---- côté client ----

    private HttpServer peer;
    private final List<JsonNode> received = new CopyOnWriteArrayList<>();
    private final List<String> versions = new CopyOnWriteArrayList<>();

    private String startPeer(boolean knowsV1) throws IOException {
        peer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        peer.createContext("/a2a", exchange -> {
            JsonNode request = JSON.readTree(exchange.getRequestBody());
            received.add(request);
            versions.add(String.valueOf(exchange.getRequestHeaders().getFirst("A2A-Version")));
            String method = request.path("method").asText();
            if (!knowsV1 && Character.isUpperCase(method.charAt(0))) {
                reply(exchange, "application/json", "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}");
                return;
            }
            if (method.equals("SendStreamingMessage")) {
                reply(exchange, "text/event-stream", String.join("\n\n",
                        "data: {\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"task\":{\"id\":\"t-9\",\"contextId\":\"ctx-9\",\"status\":{\"state\":\"TASK_STATE_WORKING\"}}}}",
                        "data: {\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"artifactUpdate\":{\"taskId\":\"t-9\",\"contextId\":\"ctx-9\",\"artifact\":{\"artifactId\":\"a\",\"parts\":[{\"text\":\"Saturation \"}]}}}}",
                        "data: {\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"artifactUpdate\":{\"taskId\":\"t-9\",\"contextId\":\"ctx-9\",\"artifact\":{\"artifactId\":\"a\",\"parts\":[{\"text\":\"dans 3 h\"}]},\"append\":true}}}",
                        "data: {\"jsonrpc\":\"2.0\",\"id\":\"1\",\"result\":{\"statusUpdate\":{\"taskId\":\"t-9\",\"contextId\":\"ctx-9\",\"status\":{\"state\":\"TASK_STATE_COMPLETED\"}}}}",
                        ""));
                return;
            }
            reply(exchange, "application/json", """
                    {"jsonrpc":"2.0","id":"1","result":{"task":{"id":"t-1","contextId":"ctx-1",
                      "status":{"state":"TASK_STATE_COMPLETED"},
                      "artifacts":[{"artifactId":"a","parts":[{"text":"ok","mediaType":"text/markdown"}]}]}}}""");
        });
        peer.start();
        return "http://127.0.0.1:" + peer.getAddress().getPort();
    }

    private static void reply(HttpExchange exchange, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private A2aAgentRecord peerRecord(String base, String tenant) {
        var card = new A2aAgentCard("Peer", "", "2.1.0",
                List.of(new A2aAgentCard.InterfaceEndpoint(base + "/a2a", "JSONRPC", "1.0", tenant)),
                new A2aAgentCard.Capabilities(true, false, false), List.of(), List.of("text/plain"),
                List.of("text/plain"), Map.of(), List.of());
        return new A2aAgentRecord("peer", "Peer", "", base, A2aAgentRecord.Origin.CONFIGURED,
                A2aAgentRecord.TrustLevel.INTERNAL, true, true, Set.of(), "", "1.0", card, NOW, "fp", NOW);
    }

    private static A2aHttpClient client() {
        var props = new A2aClientProperties("kex-a", Duration.ofSeconds(5), 65536, 2, true, List.of(),
                ".kex/unused.enc", "");
        return new A2aHttpClient(props, new A2aEndpointValidator(props), CircuitBreakerRegistry.ofDefaults(), JSON);
    }

    @Test
    void le_client_parle_v1_annonce_sa_version_et_recopie_le_tenant() throws Exception {
        String base = startPeer(true);
        try {
            A2aTask task = client().sendMessage(peerRecord(base, "acme"), "Diagnostic", null, null);

            assertThat(task.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
            assertThat(task.artifacts().getFirst().mediaType()).isEqualTo("text/markdown");
            JsonNode request = received.getFirst();
            assertThat(request.path("method").asText()).isEqualTo("SendMessage");
            assertThat(request.path("params").path("tenant").asText()).isEqualTo("acme");
            assertThat(request.path("params").path("message").path("role").asText()).isEqualTo("ROLE_USER");
            assertThat(versions).containsOnly("1.0");
        }
        finally {
            peer.stop(0);
        }
    }

    @Test
    void le_client_lit_un_flux_v1_et_reconstitue_la_tache() throws Exception {
        String base = startPeer(true);
        try {
            List<A2aStreamEvent> events = new ArrayList<>();
            A2aTask task = client().streamMessage(peerRecord(base, null), "Prévoir", null, null, events::add);

            assertThat(received.getFirst().path("method").asText()).isEqualTo("SendStreamingMessage");
            assertThat(received.getFirst().path("params").has("tenant")).isFalse();
            assertThat(task.id()).isEqualTo("t-9");
            assertThat(task.contextId()).isEqualTo("ctx-9");
            assertThat(task.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
            assertThat(task.statusMessage()).isEqualTo("Saturation dans 3 h");
            assertThat(events).hasSize(4);
            assertThat(events.getLast().terminal()).isTrue();
        }
        finally {
            peer.stop(0);
        }
    }

    @Test
    void face_a_un_pair_kex_anterieur_le_client_retombe_sur_les_anciens_noms() throws Exception {
        String base = startPeer(false);
        try {
            A2aTask task = client().getTask(peerRecord(base, null), "t-1");

            assertThat(task.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
            assertThat(received).extracting(node -> node.path("method").asText()).containsExactly("GetTask", "tasks/get");
        }
        finally {
            peer.stop(0);
        }
    }
}
