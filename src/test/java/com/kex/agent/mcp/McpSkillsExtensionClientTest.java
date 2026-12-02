// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.client.common.autoconfigure.properties.McpStreamableHttpClientProperties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpSkillsExtensionClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private HttpServer server;
    private final List<Map<String, String>> seen = new ArrayList<>();
    private final List<JsonNode> bodies = new ArrayList<>();

    private McpSkillsExtensionClient client(List<String> answers) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            seen.add(Map.of("auth", String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")),
                    "version", String.valueOf(exchange.getRequestHeaders().getFirst("MCP-Protocol-Version")),
                    "method", String.valueOf(exchange.getRequestHeaders().getFirst("Mcp-Method"))));
            bodies.add(JSON.readTree(exchange.getRequestBody()));
            String answer = answers.get(Math.min(bodies.size() - 1, answers.size() - 1));
            boolean sse = answer.startsWith("data:");
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", sse ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        var properties = new McpStreamableHttpClientProperties();
        properties.getConnections().put("kafka-explorer", new McpStreamableHttpClientProperties.ConnectionParameters(
                "http://127.0.0.1:" + server.getAddress().getPort(), "/mcp"));
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        return new McpSkillsExtensionClient(properties,
                uri -> uri.toString().startsWith(origin) ? Optional.of(Map.entry("Authorization", "Bearer secret")) : Optional.empty(),
                JSON, HttpClient.newHttpClient(), Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void lit_toutes_les_pages_avec_les_en_tetes_le_meta_et_le_jeton_de_la_connexion() throws Exception {
        var client = client(List.of(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"skills\":[{\"uri\":\"skill://a/SKILL.md\"}],\"nextCursor\":\"p2\",\"resultType\":\"complete\"}}",
                "data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"skills\":[{\"uri\":\"skill://b/SKILL.md\"}],\"resultType\":\"complete\"}}\n\n"));

        var skills = client.list("kafka-explorer");

        assertThat(skills).extracting(node -> node.path("uri").asText()).containsExactly("skill://a/SKILL.md", "skill://b/SKILL.md");
        assertThat(seen).allSatisfy(headers -> {
            assertThat(headers).containsEntry("auth", "Bearer secret").containsEntry("version", "2026-07-28")
                    .containsEntry("method", "skills/list");
        });
        assertThat(bodies.getFirst().path("method").asText()).isEqualTo("skills/list");
        assertThat(bodies.getFirst().path("params").path("_meta").path("io.modelcontextprotocol/protocolVersion").asText())
                .isEqualTo("2026-07-28");
        assertThat(bodies.get(1).path("params").path("cursor").asText()).isEqualTo("p2");
    }

    @Test
    void une_erreur_json_rpc_est_une_erreur_pas_une_liste_vide() throws Exception {
        var client = client(List.of("{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32601,\"message\":\"Method not found\"}}"));

        assertThatThrownBy(() -> client.list("kafka-explorer")).hasMessageContaining("-32601");
    }

    @Test
    void une_connexion_inconnue_est_refusee_sans_requete() throws Exception {
        var client = client(List.of("{}"));

        assertThatThrownBy(() -> client.list("ailleurs")).hasMessageContaining("ailleurs");
        assertThat(seen).isEmpty();
    }
}
