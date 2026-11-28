// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class A2aHttpClientTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private HttpServer server;
    private String baseUrl;
    private A2aHttpClient client;
    private CircuitBreakerRegistry breakers;
    private final AtomicReference<String> lastAuthHeader = new AtomicReference<>();
    private final AtomicReference<String> lastHopHeader = new AtomicReference<>();
    private final AtomicReference<String> lastVisitedHeader = new AtomicReference<>();
    private volatile int forceStatus = 200;
    private volatile boolean oversizeBody = false;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext("/.well-known/agent-card.json", exchange -> {
            lastAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            if (forceStatus == 302) {
                exchange.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            String card = """
                    {
                      "name": "Forecast Agent",
                      "description": "Analyse prédictive TimesFM",
                      "version": "1.0.1",
                      "supportedInterfaces": [
                        {"url": "%s/api/agent/a2a/v1", "protocolBinding": "JSONRPC", "protocolVersion": "1.0.1"}
                      ],
                      "capabilities": {"streaming": true, "pushNotifications": false},
                      "skills": [{"id": "lag-forecast", "name": "Prévision lag", "description": "Horizons 1h-6h"}]
                    }
                    """.formatted(baseUrl);
            reply(exchange, 200, card);
        });

        server.createContext("/api/agent/a2a/v1", exchange -> {
            lastAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastHopHeader.set(exchange.getRequestHeaders().getFirst(A2aDelegationContext.HEADER_HOP_COUNT));
            lastVisitedHeader.set(exchange.getRequestHeaders().getFirst(A2aDelegationContext.HEADER_VISITED));
            if (forceStatus != 200) {
                reply(exchange, forceStatus, "{\"error\":\"unavailable\"}");
                return;
            }
            if (oversizeBody) {
                reply(exchange, 200, "x".repeat(4096));
                return;
            }
            JsonNode req = JSON.readTree(exchange.getRequestBody());
            String method = req.path("method").asText();
            String id = req.path("id").asText();
            String response = switch (method) {
                case "message/send" -> """
                        {"jsonrpc":"2.0","id":"%s","result":{"task":{
                          "id":"task-42","contextId":"ctx-1",
                          "status":{"state":"TASK_STATE_COMPLETED","timestamp":"2026-11-28T15:00:00Z",
                            "message":{"parts":[{"text":"Lag prévu à 18 000 <script>alert(1)</script>"}]}},
                          "artifacts":[{"artifactId":"a1","name":"prevision","mediaType":"text/plain",
                            "parts":[{"text":"Horizon 2h, confiance 0.88"}]}]
                        }}}""".formatted(id);
                case "tasks/get" -> """
                        {"jsonrpc":"2.0","id":"%s","result":{
                          "id":"task-42","contextId":"ctx-1",
                          "status":{"state":"TASK_STATE_INPUT_REQUIRED","message":{"parts":[{"text":"Préciser le topic"}]}}
                        }}""".formatted(id);
                case "tasks/cancel" -> """
                        {"jsonrpc":"2.0","id":"%s","result":{
                          "id":"task-42","status":{"state":"TASK_STATE_CANCELED"}
                        }}""".formatted(id);
                default -> """
                        {"jsonrpc":"2.0","id":"%s","error":{"code":-32601,"message":"Méthode inconnue"}}""".formatted(id);
            };
            reply(exchange, 200, response);
        });
        server.start();

        var props = new A2aClientProperties("kex-supervisor", Duration.ofSeconds(5), 2048, 2,
                true, List.of(), ".kex/a2a-test.enc", "");
        breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(2).minimumNumberOfCalls(2).failureRateThreshold(50).build());
        client = new A2aHttpClient(props, new A2aEndpointValidator(props), breakers, JSON);
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    private A2aAgentRecord approvedAgent(A2aAgentCard card) {
        return new A2aAgentRecord("forecast-agent", "Forecast Agent", "desc", baseUrl,
                A2aAgentRecord.Origin.CONFIGURED, A2aAgentRecord.TrustLevel.INTERNAL,
                true, true, Set.of("lag-forecast"), "secret-token", "1.0.1",
                card, Instant.now(), "fp", Instant.now());
    }

    @Test
    void recupere_agent_card_et_envoie_lit_annule_une_tache_en_enveloppant_le_contenu_non_fiable() {
        A2aAgentCard card = client.fetchAgentCard(URI.create(baseUrl), "secret-token");
        assertThat(card.name()).isEqualTo("Forecast Agent");
        assertThat(card.protocolVersion()).isEqualTo("1.0.1");
        assertThat(lastAuthHeader.get()).isEqualTo("Bearer secret-token");

        A2aAgentRecord agent = approvedAgent(card);
        A2aTask sent = client.sendMessage(agent, "Analyse le lag", "ctx-1", null);
        assertThat(sent.id()).isEqualTo("task-42");
        assertThat(sent.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
        assertThat(sent.state().toKexStatus()).isEqualTo("COMPLETE");
        assertThat(lastHopHeader.get()).isEqualTo("1");
        assertThat(lastVisitedHeader.get()).isEqualTo("kex-supervisor,forecast-agent");

        // Contenu distant échappé dans UntrustedText pour bloquer l'injection de prompt.
        String wrapped = sent.wrappedUntrustedContent();
        assertThat(wrapped).startsWith("<tool_result tool=\"a2a:forecast-agent\" trust=\"untrusted\">")
                .contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .contains("[prevision] Horizon 2h");

        A2aTask polled = client.getTask(agent, "task-42");
        assertThat(polled.state()).isEqualTo(A2aTaskState.TASK_STATE_INPUT_REQUIRED);
        assertThat(polled.state().toKexStatus()).isEqualTo("NEEDS_INPUT");

        A2aTask canceled = client.cancelTask(agent, "task-42");
        assertThat(canceled.state()).isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
        assertThat(canceled.state().isTerminal()).isTrue();
        assertThat(canceled.state().toKexStatus()).isEqualTo("INTERRUPTED");
    }

    @Test
    void refuse_redirection_agent_non_approuve_reponse_trop_grande_et_ouvre_le_disjoncteur() {
        forceStatus = 302;
        assertThatThrownBy(() -> client.fetchAgentCard(URI.create(baseUrl), ""))
                .isInstanceOf(A2aSecurityException.class)
                .hasMessageContaining("Redirection");
        forceStatus = 200;

        A2aAgentRecord unapproved = new A2aAgentRecord("rogue", "Rogue", "", baseUrl,
                A2aAgentRecord.Origin.DISCOVERED, A2aAgentRecord.TrustLevel.UNTRUSTED,
                false, false, Set.of(), "", "", null, null, null, Instant.now());
        assertThatThrownBy(() -> client.sendMessage(unapproved, "ping", null, null))
                .isInstanceOf(A2aSecurityException.class)
                .hasMessageContaining("non approuvé");

        A2aAgentCard card = client.fetchAgentCard(URI.create(baseUrl), "");
        A2aAgentRecord agent = approvedAgent(card);

        oversizeBody = true;
        assertThatThrownBy(() -> client.getTask(agent, "task-42"))
                .isInstanceOf(A2aProtocolException.class)
                .hasMessageContaining("limite autorisée");
        oversizeBody = false;

        forceStatus = 503;
        assertThatThrownBy(() -> client.getTask(agent, "task-42")).isInstanceOf(A2aUnavailableException.class);
        assertThatThrownBy(() -> client.getTask(agent, "task-42")).isInstanceOf(A2aUnavailableException.class);
        assertThatThrownBy(() -> client.getTask(agent, "task-42"))
                .isInstanceOf(A2aUnavailableException.class)
                .hasMessageContaining("Disjoncteur ouvert");
    }

    @Test
    void etats_inconnus_valent_unspecified_et_partiel() {
        assertThat(A2aTaskState.fromProtocol(null)).isEqualTo(A2aTaskState.TASK_STATE_UNSPECIFIED);
        assertThat(A2aTaskState.fromProtocol("something-weird")).isEqualTo(A2aTaskState.TASK_STATE_UNSPECIFIED);
        assertThat(A2aTaskState.TASK_STATE_UNSPECIFIED.toKexStatus()).isEqualTo("PARTIAL");
        assertThat(A2aTaskState.fromProtocol("working")).isEqualTo(A2aTaskState.TASK_STATE_WORKING);
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
