// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Un Explorer en mémoire qui suit les règles de {@code MetricService.reconcile} : identifiant de
 * métrique dérivé de (managedBy, clé), rejeu du même identifiant de commande = {@code UNCHANGED},
 * changement d'état seul refusé sans métrique existante. On peut le couper, ou lui faire perdre sa
 * réponse après avoir appliqué — la panne qui rend un doublon possible.
 */
final class FakeExplorer implements AutoCloseable {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    final Map<String, ObjectNode> metrics = new LinkedHashMap<>();
    final AtomicInteger creations = new AtomicInteger();
    final List<String> commandIds = new ArrayList<>();
    final List<String> authorizations = new ArrayList<>();
    volatile boolean down;
    volatile boolean loseNextResponse;
    volatile String rejectKey;
    private HttpServer server;
    private int port;

    FakeExplorer start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        port = server.getAddress().getPort();
        server.createContext("/api/mcp/metrics/reconcile", this::reconcile);
        server.createContext("/api/metrics", this::list);
        server.start();
        return this;
    }

    String url() {
        return "http://127.0.0.1:" + port;
    }

    void stop() {
        server.stop(0);
    }

    @Override
    public void close() {
        stop();
    }

    private synchronized void reconcile(HttpExchange exchange) throws IOException {
        if (down) {
            reply(exchange, 503, "{\"error\":\"down\"}");
            return;
        }
        authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
        String commandId = exchange.getRequestHeaders().getFirst("X-Command-Id");
        commandIds.add(commandId);
        JsonNode request = MAPPER.readTree(exchange.getRequestBody());
        String managedBy = request.path("managedBy").asText();
        ArrayNode outcomes = MAPPER.createArrayNode();
        for (JsonNode command : request.path("commands")) {
            outcomes.add(apply(managedBy, commandId, command));
        }
        if (loseNextResponse) {
            loseNextResponse = false;
            reply(exchange, 502, "{\"error\":\"gateway\"}");
            return;
        }
        ObjectNode response = MAPPER.createObjectNode().put("commandId", commandId);
        response.set("outcomes", outcomes);
        reply(exchange, 200, MAPPER.writeValueAsString(response));
    }

    private ObjectNode apply(String managedBy, String commandId, JsonNode command) {
        String key = command.path("externalKey").asText();
        String id = "managed-" + UUID.nameUUIDFromBytes((managedBy + "\n" + key).getBytes(StandardCharsets.UTF_8));
        String state = command.path("state").asText("ACTIVE");
        ObjectNode outcome = MAPPER.createObjectNode().put("externalKey", key).put("metricId", id)
                .put("commandId", commandId);
        ObjectNode previous = metrics.get(id);
        if (key.equals(rejectKey)) {
            return outcome.put("result", "REJECTED").put("error", "topic inconnu");
        }
        if (previous != null && commandId.equals(previous.path("management").path("lastCommandId").asText())) {
            return outcome.put("result", "UNCHANGED").put("state", previous.path("management").path("state").asText());
        }
        JsonNode definition = command.get("metric");
        if (definition == null || definition.isNull()) {
            if (previous == null) {
                return outcome.put("result", "REJECTED").put("error", "No metric exists for this key");
            }
            management(previous, managedBy, key, state, commandId);
            return outcome.put("result", "STATE_CHANGED").put("state", state);
        }
        ObjectNode stored = definition.deepCopy();
        stored.put("id", id);
        management(stored, managedBy, key, state, commandId);
        metrics.put(id, stored);
        if (previous == null) {
            creations.incrementAndGet();
        }
        return outcome.put("result", previous == null ? "CREATED" : "UPDATED").put("state", state);
    }

    private static void management(ObjectNode metric, String managedBy, String key, String state, String commandId) {
        metric.putObject("management").put("managedBy", managedBy).put("externalKey", key).put("state", state)
                .put("lastCommandId", commandId).put("stateChangedAt", 1L);
    }

    private synchronized void list(HttpExchange exchange) throws IOException {
        if (down) {
            reply(exchange, 503, "{}");
            return;
        }
        ArrayNode list = MAPPER.createArrayNode();
        metrics.values().forEach(list::add);
        reply(exchange, 200, MAPPER.writeValueAsString(list));
    }

    ObjectNode byKey(String key) {
        return metrics.values().stream().filter(m -> key.equals(m.path("management").path("externalKey").asText()))
                .findFirst().orElseThrow();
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
