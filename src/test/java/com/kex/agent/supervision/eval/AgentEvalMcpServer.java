// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** MCP fake at the network boundary; the real SDK, tool policy and model run unchanged. */
public final class AgentEvalMcpServer implements AutoCloseable {
    public static final String TOKEN = "agent-evaluation-only";
    private final HttpServer server;
    private final List<AgentEvalScoring.Call> calls = new CopyOnWriteArrayList<>();
    // Ce que la fixture sert : un catalogue et une réponse par outil. Choisi par scénario de
    // supervision, ou tour par tour pour une conversation dont la donnée change entre deux tours.
    private volatile List<Map<String, Object>> tools;
    private volatile Map<String, Map<String, Object>> responses;

    public AgentEvalMcpServer() throws IOException {
        AgentEvalCorpus.Scenario first = AgentEvalCorpus.load().getFirst();
        tools = first.tools();
        responses = first.responses();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", this::handle);
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public void select(AgentEvalCorpus.Scenario selected) {
        select(selected.tools(), selected.responses());
    }

    /** Sert ce catalogue et ces réponses à partir de maintenant, et oublie les appels comptés jusque-là. */
    public void select(List<Map<String, Object>> catalogue, Map<String, Map<String, Object>> answers) {
        tools = List.copyOf(catalogue);
        responses = Map.copyOf(answers);
        calls.clear();
    }

    public List<AgentEvalScoring.Call> calls() {
        return List.copyOf(calls);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            JsonNode request = AgentEvalCorpus.JSON.readTree(exchange.getRequestBody());
            JsonNode id = request.get("id");
            if (id == null || id.isNull()) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            Object result = switch (request.path("method").asText()) {
                case "initialize" -> Map.of("protocolVersion", "2025-06-18", "capabilities", Map.of("tools", Map.of()),
                        "serverInfo", Map.of("name", "agent-eval-fixture", "version", "1.0"));
                case "tools/list" -> Map.of("tools", tools);
                case "tools/call" -> call(request);
                case "resources/list" -> Map.of("resources", List.of());
                case "prompts/list" -> Map.of("prompts", List.of());
                default -> Map.of();
            };
            byte[] response = AgentEvalCorpus.JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", id,
                    "result", result)).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("Mcp-Session-Id", "eval-session");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
        }
    }

    private Object call(JsonNode request) throws IOException {
        String name = request.path("params").path("name").asText();
        Map<String, Object> arguments = AgentEvalCorpus.JSON.convertValue(request.path("params").path("arguments"),
                new TypeReference<>() { });
        calls.add(new AgentEvalScoring.Call(name, arguments));
        Map<String, Object> payload = byArgument(responses.get(name), arguments);
        if (payload == null) {
            return Map.of("content", List.of(Map.of("type", "text", "text", "Unknown fixture tool")), "isError", true);
        }
        return Map.of("content", List.of(Map.of("type", "text", "text", AgentEvalCorpus.JSON.writeValueAsString(payload))),
                "isError", Boolean.TRUE.equals(payload.get("_isError")));
    }

    /**
     * Une réponse qui dépend d'un argument ({@code kex_consumer_lag} par topic) :
     * {@code {"_byArgument": {"name": "topic", "values": {"orders": {...}}}}}. Une valeur sans réponse
     * rend {@code null}, donc l'erreur « outil inconnu » : une fixture muette ne répond pas zéro.
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> byArgument(Map<String, Object> payload, Map<String, Object> arguments) {
        if (payload == null || !(payload.get("_byArgument") instanceof Map<?, ?> rule)) return payload;
        Object value = arguments == null ? null : arguments.get(String.valueOf(rule.get("name")));
        return rule.get("values") instanceof Map<?, ?> values && values.get(String.valueOf(value)) instanceof Map<?, ?> chosen
                ? (Map<String, Object>) chosen : null;
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
