// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.config.ActorIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/**
 * Endpoints du serveur A2A v1.0.1 : Agent Card ({@code /.well-known/agent-card.json}) et transport
 * JSON-RPC 2.0 ({@code POST /api/agent/a2a/v1}).
 *
 * <p>Désactivé par défaut ({@code kex.a2a.server.enabled=false}).
 */
@RestController
@ConditionalOnProperty(prefix = "kex.a2a.server", name = "enabled", havingValue = "true")
public class A2aServerController {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private final A2aServerService server;
    private final A2aServerProperties properties;

    public A2aServerController(A2aServerService server, A2aServerProperties properties) {
        this.server = server;
        this.properties = properties;
    }

    @GetMapping(path = "/.well-known/agent-card.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public A2aAgentCard agentCard() {
        return server.agentCard();
    }

    @PostMapping(path = "/api/agent/a2a/v1",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> jsonRpc(
            @RequestBody(required = false) String rawBody,
            @RequestHeader(value = A2aDelegationContext.HEADER_HOP_COUNT, required = false) String hopCount,
            @RequestHeader(value = A2aDelegationContext.HEADER_MAX_DEPTH, required = false) String maxDepth,
            @RequestHeader(value = A2aDelegationContext.HEADER_VISITED, required = false) String visited,
            Principal principal) {
        if (rawBody == null || rawBody.isBlank()) {
            return rpcError(null, -32600, "Requête JSON-RPC vide");
        }
        if (rawBody.getBytes(StandardCharsets.UTF_8).length > properties.maxRequestBytes()) {
            return rpcError(null, -32600, "Requête JSON-RPC au-delà de la limite autorisée");
        }
        JsonNode root;
        try {
            root = JSON.readTree(rawBody);
        }
        catch (JsonProcessingException ex) {
            return rpcError(null, -32700, "JSON-RPC mal formé");
        }
        Object id = extractId(root.get("id"));
        if (!"2.0".equals(root.path("jsonrpc").asText()) || !root.path("method").isTextual()) {
            return rpcError(id, -32600, "Enveloppe JSON-RPC 2.0 invalide");
        }
        String method = root.path("method").asText();
        JsonNode params = root.path("params");
        String tenant = ActorIdentity.tenantOf(principal);
        String actor = principal == null ? "Anonyme" : principal.getName();

        try {
            return switch (method) {
                case "message/send" -> handleMessageSend(id, tenant, actor, params, hopCount, maxDepth, visited);
                case "tasks/get" -> handleTasksGet(id, tenant, params);
                case "tasks/cancel" -> handleTasksCancel(id, tenant, actor, params);
                default -> rpcError(id, -32601, "Méthode A2A non supportée : " + method);
            };
        }
        catch (A2aDelegationLoopException ex) {
            return rpcError(id, -32002, ex.getMessage());
        }
        catch (IllegalArgumentException ex) {
            return rpcError(id, -32602, ex.getMessage());
        }
        catch (A2aServerBusyException ex) {
            return rpcError(id, -32603, ex.getMessage());
        }
        catch (RuntimeException ex) {
            // Une réponse JSON-RPC, jamais une page d'erreur HTTP 500, et rien de la cause interne.
            return rpcError(id, -32603, "Erreur interne du serveur A2A");
        }
    }

    @PostMapping(path = "/api/agent/a2a/v1/stream",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> jsonRpcStream(
            @RequestBody(required = false) String rawBody,
            @RequestHeader(value = A2aDelegationContext.HEADER_HOP_COUNT, required = false) String hopCount,
            @RequestHeader(value = A2aDelegationContext.HEADER_MAX_DEPTH, required = false) String maxDepth,
            @RequestHeader(value = A2aDelegationContext.HEADER_VISITED, required = false) String visited,
            Principal principal) {
        if (rawBody == null || rawBody.isBlank()) {
            return sseError(null, -32600, "Requête JSON-RPC vide");
        }
        if (rawBody.getBytes(StandardCharsets.UTF_8).length > properties.maxRequestBytes()) {
            return sseError(null, -32600, "Requête JSON-RPC au-delà de la limite autorisée");
        }
        JsonNode root;
        try {
            root = JSON.readTree(rawBody);
        }
        catch (JsonProcessingException ex) {
            return sseError(null, -32700, "JSON-RPC mal formé");
        }
        Object id = extractId(root.get("id"));
        if (!"2.0".equals(root.path("jsonrpc").asText()) || !root.path("method").isTextual()) {
            return sseError(id, -32600, "Enveloppe JSON-RPC 2.0 invalide");
        }
        String method = root.path("method").asText();
        JsonNode params = root.path("params");
        String tenant = ActorIdentity.tenantOf(principal);
        String actor = principal == null ? "Anonyme" : principal.getName();

        try {
            return switch (method) {
                case "message/stream" -> {
                    JsonNode msgNode = params.path("message");
                    String text = extractText(msgNode.path("parts"));
                    String contextId = msgNode.path("contextId").asText(null);
                    yield server.handleMessageStream(tenant, actor, text, contextId, hopCount, maxDepth, visited)
                            .map(event -> toSseEvent(id, event));
                }
                case "tasks/resubscribe" -> {
                    String taskId = params.path("id").asText("");
                    if (taskId.isBlank()) {
                        yield sseError(id, -32602, "Paramètre 'id' requis pour tasks/resubscribe");
                    }
                    yield server.resubscribeTask(tenant, taskId)
                            .map(events -> events.map(event -> toSseEvent(id, event)))
                            .orElseGet(() -> sseError(id, -32001, "Tâche A2A introuvable : " + taskId));
                }
                default -> sseError(id, -32601, "Méthode SSE A2A non supportée : " + method);
            };
        }
        catch (A2aDelegationLoopException ex) {
            return sseError(id, -32002, ex.getMessage());
        }
        catch (IllegalArgumentException ex) {
            return sseError(id, -32602, ex.getMessage());
        }
        catch (A2aServerBusyException ex) {
            return sseError(id, -32603, ex.getMessage());
        }
        catch (RuntimeException ex) {
            return sseError(id, -32603, "Erreur interne du serveur A2A");
        }
    }

    private static ServerSentEvent<String> toSseEvent(Object id, A2aStreamEvent event) {
        boolean isArtifactChunk = !event.terminal() && !event.chunk().isEmpty();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("taskId", event.taskId());
        result.put("final", event.terminal());
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("state", event.state().name());
        status.put("timestamp", event.observedAt());
        if (!isArtifactChunk && !event.chunk().isEmpty()) {
            status.put("message", Map.of("role", "ROLE_AGENT", "parts", List.of(Map.of("text", event.chunk()))));
        }
        result.put("status", status);
        if (isArtifactChunk) {
            result.put("artifact", Map.of(
                    "artifactId", "art-" + event.taskId(),
                    "name", "response",
                    "mediaType", "text/markdown",
                    "parts", List.of(Map.of("text", event.chunk()))));
        }
        return ServerSentEvent.<String>builder()
                .event(isArtifactChunk ? "artifact-update" : "status")
                .data(serialize(rpcResult(id, result)))
                .build();
    }

    private static Flux<ServerSentEvent<String>> sseError(Object id, int code, String message) {
        return Flux.just(ServerSentEvent.<String>builder()
                .event("error")
                .data(serialize(rpcError(id, code, message)))
                .build());
    }

    private static String serialize(Object payload) {
        try {
            return JSON.writeValueAsString(payload);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Sérialisation SSE A2A impossible", ex);
        }
    }

    private Map<String, Object> handleMessageSend(Object id, String tenant, String actor, JsonNode params,
                                                  String hopCount, String maxDepth, String visited) {
        JsonNode msgNode = params.path("message");
        String text = extractText(msgNode.path("parts"));
        String contextId = msgNode.path("contextId").asText(null);
        A2aTask task = server.handleMessageSend(tenant, actor, text, contextId, hopCount, maxDepth, visited);
        return rpcResult(id, Map.of("task", toProtocolTask(task)));
    }

    private Map<String, Object> handleTasksGet(Object id, String tenant, JsonNode params) {
        String taskId = params.path("id").asText("");
        if (taskId.isBlank()) {
            return rpcError(id, -32602, "Paramètre 'id' requis pour tasks/get");
        }
        return server.getTask(tenant, taskId)
                .map(task -> rpcResult(id, toProtocolTask(task)))
                .orElseGet(() -> rpcError(id, -32001, "Tâche A2A introuvable : " + taskId));
    }

    private Map<String, Object> handleTasksCancel(Object id, String tenant, String actor, JsonNode params) {
        String taskId = params.path("id").asText("");
        if (taskId.isBlank()) {
            return rpcError(id, -32602, "Paramètre 'id' requis pour tasks/cancel");
        }
        return server.cancelTask(tenant, actor, taskId)
                .map(task -> rpcResult(id, toProtocolTask(task)))
                .orElseGet(() -> rpcError(id, -32001, "Tâche A2A introuvable : " + taskId));
    }

    private static Map<String, Object> toProtocolTask(A2aTask task) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("state", task.state().name());
        status.put("timestamp", task.observedAt());
        if (task.statusMessage() != null && !task.statusMessage().isBlank()) {
            status.put("message", Map.of("role", "ROLE_AGENT", "parts", List.of(Map.of("text", task.statusMessage()))));
        }
        List<Map<String, Object>> artifacts = new ArrayList<>();
        for (A2aTask.Artifact art : task.artifacts()) {
            artifacts.add(Map.of(
                    "artifactId", art.artifactId(),
                    "name", art.name(),
                    "mediaType", art.mediaType(),
                    "parts", List.of(Map.of("text", art.text()))));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", task.id());
        if (task.contextId() != null) result.put("contextId", task.contextId());
        result.put("status", status);
        result.put("artifacts", artifacts);
        return result;
    }

    private static String extractText(JsonNode parts) {
        if (parts == null || !parts.isArray()) return "";
        List<String> lines = new ArrayList<>();
        for (JsonNode part : parts) {
            if (part.has("text") && part.get("text").isTextual()) {
                lines.add(part.get("text").asText());
            }
        }
        return String.join("\n", lines).trim();
    }

    private static Object extractId(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return null;
        if (node.isNumber()) return node.numberValue();
        return node.asText();
    }

    private static Map<String, Object> rpcResult(Object id, Object result) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("jsonrpc", "2.0");
        envelope.put("id", id);
        envelope.put("result", result);
        return envelope;
    }

    private static Map<String, Object> rpcError(Object id, int code, String message) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("jsonrpc", "2.0");
        envelope.put("id", id);
        envelope.put("error", Map.of("code", code, "message", message));
        return envelope;
    }
}
