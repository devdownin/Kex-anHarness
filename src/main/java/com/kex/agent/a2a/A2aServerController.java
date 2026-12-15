// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.config.ActorIdentity;
import com.kex.agent.ui.A2ui;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

/**
 * Serveur A2A v1.0, binding JSON-RPC 2.0 : Agent Card ({@code /.well-known/agent-card.json}) et un
 * seul point d'entrée ({@code POST /api/agent/a2a/v1}) qui répond en JSON, ou en
 * {@code text/event-stream} pour {@code SendStreamingMessage} et {@code SubscribeToTask}, comme
 * l'exige la spécification (§9.4.2).
 *
 * <p>Les noms de méthode sont ceux de la v1.0 ({@code SendMessage}, {@code GetTask}…). Les noms
 * antérieurs ({@code message/send}, {@code tasks/get}, {@code tasks/cancel}) restent acceptés au
 * même point d'entrée, et {@code POST /api/agent/a2a/v1/stream} garde l'ancien format d'événements :
 * c'est ce que parlent les clients Kex jusqu'à la 0.43, qui ne savent rien d'autre.
 *
 * <p>Désactivé par défaut ({@code kex.a2a.server.enabled=false}).
 */
@RestController
@ConditionalOnProperty(prefix = "kex.a2a.server", name = "enabled", havingValue = "true")
public class A2aServerController {

    static final String VERSION_HEADER = "A2A-Version";
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Set<String> TEXT_OUTPUT_MODES = Set.of("text/markdown", "text/plain", "text/*", "*/*");
    /** Code propre à Kex, hors de la plage réservée à A2A (-32001 à -32099) : boucle ou profondeur de délégation. */
    static final int DELEGATION_REFUSED = -31001;

    private final A2aServerService server;
    private final A2aServerProperties properties;

    public A2aServerController(A2aServerService server, A2aServerProperties properties) {
        this.server = server;
        this.properties = properties;
    }

    /** Une réponse : un objet JSON-RPC, ou un flux d'objets JSON-RPC. */
    sealed interface RpcReply {
        record Json(Map<String, Object> body) implements RpcReply {
        }

        record Stream(Flux<Map<String, Object>> events) implements RpcReply {
        }
    }

    /**
     * La carte est publique : un pair doit pouvoir la lire avant de savoir comment s'authentifier,
     * ce qu'elle lui dit justement ({@code securitySchemes}). Elle ne contient rien d'interne.
     */
    @GetMapping(path = "/.well-known/agent-card.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<A2aAgentCard> agentCard() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(5))).body(server.agentCard());
    }

    @PostMapping(path = "/api/agent/a2a/v1", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ResponseBodyEmitter> jsonRpc(
            HttpServletRequest request,
            @RequestHeader(value = A2aDelegationContext.HEADER_HOP_COUNT, required = false) String hopCount,
            @RequestHeader(value = A2aDelegationContext.HEADER_MAX_DEPTH, required = false) String maxDepth,
            @RequestHeader(value = A2aDelegationContext.HEADER_VISITED, required = false) String visited,
            @RequestHeader(value = VERSION_HEADER, required = false) String versionHeader,
            @RequestParam(value = VERSION_HEADER, required = false) String versionParam,
            Principal principal) throws IOException {
        String rawBody = readBounded(request);
        RpcReply reply = rawBody == null
                ? json(rpcError(null, -32600, "Requête JSON-RPC au-delà de la limite autorisée"))
                : dispatch(rawBody, hopCount, maxDepth, visited,
                versionHeader != null ? versionHeader : versionParam, principal);
        if (reply instanceof RpcReply.Json json) {
            ResponseBodyEmitter emitter = new ResponseBodyEmitter();
            emitter.send(json.body(), MediaType.APPLICATION_JSON);
            emitter.complete();
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(emitter);
        }
        Flux<Map<String, Object>> events = ((RpcReply.Stream) reply).events();
        // Pas d'expiration côté conteneur : la durée est bornée par le service (task-timeout).
        SseEmitter emitter = new SseEmitter(0L);
        Disposable subscription = events.subscribe(
                event -> {
                    try {
                        emitter.send(SseEmitter.event().data(serialize(event), MediaType.APPLICATION_JSON));
                    }
                    catch (IOException ex) {
                        throw new IllegalStateException("Client A2A déconnecté", ex);
                    }
                },
                emitter::completeWithError,
                emitter::complete);
        // Un client parti annule l'abonnement, donc la tâche (voir A2aServerService).
        emitter.onTimeout(subscription::dispose);
        emitter.onError(ignored -> subscription.dispose());
        emitter.onCompletion(subscription::dispose);
        return ResponseEntity.ok().body(emitter);
    }

    /**
     * Le corps, lu au plus jusqu'à {@code max-request-bytes} ; {@code null} au-delà. Un
     * {@code @RequestBody String} lisait tout le corps en mémoire avant que la limite soit
     * contrôlée : elle ne bornait que le traitement, pas la lecture.
     */
    private String readBounded(HttpServletRequest request) throws IOException {
        int limit = properties.maxRequestBytes();
        if (request.getContentLengthLong() > limit) return null;
        byte[] bytes = request.getInputStream().readNBytes(limit + 1);
        if (bytes.length > limit) return null;
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** Raccourci des tests et des appels en processus : la réponse JSON d'une méthode non diffusée. */
    Map<String, Object> call(String rawBody, String hopCount, String maxDepth, String visited, Principal principal) {
        RpcReply reply = dispatch(rawBody, hopCount, maxDepth, visited, null, principal);
        if (reply instanceof RpcReply.Json json) return json.body();
        throw new IllegalStateException("Méthode diffusée : utiliser dispatch()");
    }

    RpcReply dispatch(String rawBody, String hopCount, String maxDepth, String visited, String version,
                      Principal principal) {
        if (rawBody == null || rawBody.isBlank()) {
            return json(rpcError(null, -32600, "Requête JSON-RPC vide"));
        }
        if (rawBody.getBytes(StandardCharsets.UTF_8).length > properties.maxRequestBytes()) {
            return json(rpcError(null, -32600, "Requête JSON-RPC au-delà de la limite autorisée"));
        }
        JsonNode root;
        try {
            root = JSON.readTree(rawBody);
        }
        catch (JsonProcessingException ex) {
            return json(rpcError(null, -32700, "JSON-RPC mal formé"));
        }
        Object id = extractId(root.get("id"));
        if (!"2.0".equals(root.path("jsonrpc").asText()) || !root.path("method").isTextual()) {
            return json(rpcError(id, -32600, "Enveloppe JSON-RPC 2.0 invalide"));
        }
        // Un en-tête absent est toléré (clients Kex antérieurs) ; une version nommée doit être la nôtre.
        if (version != null && !version.isBlank() && !majorMinor(version).equals(A2aServerService.PROTOCOL_VERSION)) {
            return json(rpcError(id, -32009, "Version A2A non prise en charge : " + version.trim()
                    + " (seule " + A2aServerService.PROTOCOL_VERSION + " l'est)"));
        }
        String method = root.path("method").asText();
        JsonNode params = root.path("params");
        String tenant = ActorIdentity.tenantOf(principal);
        String actor = principal == null ? "Anonyme" : principal.getName();

        try {
            return switch (method) {
                case "SendMessage" -> {
                    Map<String, Object> invalid = validateSend(id, params);
                    yield invalid != null ? json(invalid) : json(handleMessageSend(id, tenant, actor, params,
                            hopCount, maxDepth, visited));
                }
                case "message/send" -> json(handleMessageSend(id, tenant, actor, params, hopCount, maxDepth, visited));
                case "GetTask", "tasks/get" -> json(handleTasksGet(id, tenant, params));
                case "CancelTask", "tasks/cancel" -> json(handleTasksCancel(id, tenant, actor, params));
                case "SendStreamingMessage" -> {
                    Map<String, Object> invalid = validateSend(id, params);
                    if (invalid != null) yield json(invalid);
                    JsonNode message = params.path("message");
                    Flux<A2aStreamEvent> events = server.handleMessageStream(tenant, actor,
                            extractText(message.path("parts")), message.path("contextId").asText(null),
                            hopCount, maxDepth, visited, A2uiNegotiation.accepts(message));
                    yield new RpcReply.Stream(toStreamResponses(id, events));
                }
                case "SubscribeToTask" -> {
                    String taskId = params.path("id").asText("");
                    if (taskId.isBlank()) yield json(rpcError(id, -32602, "Paramètre 'id' requis"));
                    var task = server.getTask(tenant, taskId);
                    if (task.isEmpty()) yield json(rpcError(id, -32001, "Tâche A2A introuvable : " + taskId));
                    if (task.get().state().isTerminal()) {
                        yield json(rpcError(id, -32004, "Tâche déjà terminée (" + task.get().state() + ")"));
                    }
                    yield new RpcReply.Stream(toStreamResponses(id, server.resubscribeTask(tenant, taskId).orElseThrow()));
                }
                case "ListTasks" -> json(rpcError(id, -32004, "ListTasks n'est pas pris en charge par ce serveur"));
                case "GetExtendedAgentCard" -> json(rpcError(id, -32007, "Aucune carte étendue n'est configurée"));
                case "CreateTaskPushNotificationConfig", "GetTaskPushNotificationConfig",
                        "ListTaskPushNotificationConfigs", "DeleteTaskPushNotificationConfig" ->
                        json(rpcError(id, -32003, "Notifications push non prises en charge"));
                default -> json(rpcError(id, -32601, "Méthode A2A non supportée : " + method));
            };
        }
        catch (A2aDelegationLoopException ex) {
            return json(rpcError(id, DELEGATION_REFUSED, ex.getMessage()));
        }
        catch (IllegalArgumentException ex) {
            return json(rpcError(id, -32602, ex.getMessage()));
        }
        catch (A2aServerBusyException ex) {
            return json(rpcError(id, -32603, ex.getMessage()));
        }
        catch (RuntimeException ex) {
            // Une réponse JSON-RPC, jamais une page d'erreur HTTP 500, et rien de la cause interne.
            return json(rpcError(id, -32603, "Erreur interne du serveur A2A"));
        }
    }

    /**
     * Ancien point d'entrée SSE ({@code message/stream}, {@code tasks/resubscribe}) et ancien format
     * d'événements, pour les clients Kex jusqu'à la 0.43. Un client v1.0 utilise
     * {@code SendStreamingMessage} sur {@code /api/agent/a2a/v1}.
     */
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
                            .map(event -> toLegacySseEvent(id, event));
                }
                case "tasks/resubscribe" -> {
                    String taskId = params.path("id").asText("");
                    if (taskId.isBlank()) {
                        yield sseError(id, -32602, "Paramètre 'id' requis pour tasks/resubscribe");
                    }
                    yield server.resubscribeTask(tenant, taskId)
                            .map(events -> events.map(event -> toLegacySseEvent(id, event)))
                            .orElseGet(() -> sseError(id, -32001, "Tâche A2A introuvable : " + taskId));
                }
                default -> sseError(id, -32601, "Méthode SSE A2A non supportée : " + method);
            };
        }
        catch (A2aDelegationLoopException ex) {
            return sseError(id, DELEGATION_REFUSED, ex.getMessage());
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

    /**
     * {@code StreamResponse} v1.0 : la tâche d'abord, puis un {@code artifactUpdate} par fragment de
     * texte et un {@code statusUpdate} par changement d'état ; l'état terminal clôt le flux.
     */
    private static Flux<Map<String, Object>> toStreamResponses(Object id, Flux<A2aStreamEvent> events) {
        // Le premier fragment de texte crée l'artefact de réponse, les suivants s'y ajoutent : une vue
        // A2UI reçue avant lui ne doit pas faire croire au client que l'artefact existe déjà.
        java.util.concurrent.atomic.AtomicBoolean textStarted = new java.util.concurrent.atomic.AtomicBoolean();
        return events.index().map(indexed -> {
            A2aStreamEvent event = indexed.getT2();
            Map<String, Object> result = new LinkedHashMap<>();
            if (indexed.getT1() > 0 && event.carriesView()) {
                Map<String, Object> update = new LinkedHashMap<>();
                update.put("taskId", event.taskId());
                update.put("contextId", event.contextId());
                update.put("artifact", protocolArtifact(event.view()));
                update.put("append", false);
                update.put("lastChunk", true);
                result.put("artifactUpdate", update);
            }
            else if (indexed.getT1() == 0) {
                Map<String, Object> task = new LinkedHashMap<>();
                task.put("id", event.taskId());
                if (!event.contextId().isBlank()) task.put("contextId", event.contextId());
                task.put("status", status(event.state(), event.observedAt(), event.terminal() ? event.chunk() : ""));
                result.put("task", task);
            }
            else if (!event.terminal() && !event.chunk().isEmpty()) {
                Map<String, Object> update = new LinkedHashMap<>();
                update.put("taskId", event.taskId());
                update.put("contextId", event.contextId());
                update.put("artifact", Map.of(
                        "artifactId", "art-" + event.taskId(),
                        "name", "response",
                        "parts", List.of(textPart(event.chunk()))));
                update.put("append", textStarted.getAndSet(true));
                update.put("lastChunk", false);
                result.put("artifactUpdate", update);
            }
            else {
                Map<String, Object> update = new LinkedHashMap<>();
                update.put("taskId", event.taskId());
                update.put("contextId", event.contextId());
                update.put("status", status(event.state(), event.observedAt(), event.chunk()));
                result.put("statusUpdate", update);
            }
            return rpcResult(id, result);
        });
    }

    private static Map<String, Object> status(A2aTaskState state, String timestamp, String text) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("state", state.name());
        if (timestamp != null && !timestamp.isBlank()) status.put("timestamp", timestamp);
        if (text != null && !text.isBlank()) status.put("message", agentMessage(text));
        return status;
    }

    private static Map<String, Object> agentMessage(String text) {
        return Map.of("messageId", UUID.randomUUID().toString(), "role", "ROLE_AGENT", "parts", List.of(textPart(text)));
    }

    private static Map<String, Object> textPart(String text) {
        return Map.of("text", text, "mediaType", "text/markdown");
    }

    /** Ancien format (clients Kex jusqu'à la 0.43) : un objet plat, {@code final} et un nom d'événement. */
    private static ServerSentEvent<String> toLegacySseEvent(Object id, A2aStreamEvent event) {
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

    /**
     * Ce que la v1.0 exige d'un {@code SendMessageRequest} et ce que ce serveur sait honorer. Les
     * anciens noms de méthode n'y passent pas : les clients Kex antérieurs n'envoyaient pas tout.
     */
    private static Map<String, Object> validateSend(Object id, JsonNode params) {
        JsonNode message = params.path("message");
        if (!message.isObject()) return rpcError(id, -32602, "Paramètre 'message' requis");
        if (message.path("messageId").asText("").isBlank()) return rpcError(id, -32602, "'message.messageId' requis");
        if (!"ROLE_USER".equals(message.path("role").asText())) {
            return rpcError(id, -32602, "'message.role' doit valoir ROLE_USER");
        }
        if (!message.path("parts").isArray() || message.path("parts").isEmpty()) {
            return rpcError(id, -32602, "'message.parts' doit contenir au moins une partie");
        }
        if (extractText(message.path("parts")).isBlank()) {
            return rpcError(id, -32005, "Seules les parties texte sont prises en charge");
        }
        JsonNode configuration = params.path("configuration");
        if (configuration.path("returnImmediately").asBoolean(false)) {
            // L'exécution reste liée à la requête : rendre la main avant la fin, ce serait l'abandonner.
            return rpcError(id, -32004, "returnImmediately n'est pas pris en charge : utiliser SendStreamingMessage");
        }
        JsonNode accepted = configuration.path("acceptedOutputModes");
        if (accepted.isArray() && !accepted.isEmpty()) {
            boolean text = false;
            for (JsonNode mode : accepted) {
                text |= TEXT_OUTPUT_MODES.contains(mode.asText("").toLowerCase(Locale.ROOT));
            }
            if (!text) return rpcError(id, -32005, "Ce serveur ne produit que du texte (text/markdown)");
        }
        return null;
    }

    private Map<String, Object> handleMessageSend(Object id, String tenant, String actor, JsonNode params,
                                                  String hopCount, String maxDepth, String visited) {
        JsonNode msgNode = params.path("message");
        String text = extractText(msgNode.path("parts"));
        String contextId = msgNode.path("contextId").asText(null);
        A2aTask task = server.handleMessageSend(tenant, actor, text, contextId, hopCount, maxDepth, visited,
                A2uiNegotiation.accepts(msgNode));
        return rpcResult(id, Map.of("task", toProtocolTask(task)));
    }

    private Map<String, Object> handleTasksGet(Object id, String tenant, JsonNode params) {
        String taskId = params.path("id").asText("");
        if (taskId.isBlank()) {
            return rpcError(id, -32602, "Paramètre 'id' requis");
        }
        return server.getTask(tenant, taskId)
                .map(task -> rpcResult(id, toProtocolTask(task)))
                .orElseGet(() -> rpcError(id, -32001, "Tâche A2A introuvable : " + taskId));
    }

    private Map<String, Object> handleTasksCancel(Object id, String tenant, String actor, JsonNode params) {
        String taskId = params.path("id").asText("");
        if (taskId.isBlank()) {
            return rpcError(id, -32602, "Paramètre 'id' requis");
        }
        var current = server.getTask(tenant, taskId);
        if (current.isEmpty()) return rpcError(id, -32001, "Tâche A2A introuvable : " + taskId);
        if (current.get().state().isTerminal()) {
            return rpcError(id, -32002, "Tâche déjà terminée (" + current.get().state() + ") : elle ne peut plus être annulée");
        }
        return server.cancelTask(tenant, actor, taskId)
                .map(task -> rpcResult(id, toProtocolTask(task)))
                .orElseGet(() -> rpcError(id, -32001, "Tâche A2A introuvable : " + taskId));
    }

    private static Map<String, Object> toProtocolTask(A2aTask task) {
        List<Map<String, Object>> artifacts = new ArrayList<>();
        for (A2aTask.Artifact art : task.artifacts()) {
            artifacts.add(protocolArtifact(art));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", task.id());
        if (task.contextId() != null) result.put("contextId", task.contextId());
        result.put("status", status(task.state(), task.observedAt(), task.statusMessage()));
        result.put("artifacts", artifacts);
        return result;
    }

    /**
     * Une vue A2UI devient une {@code DataPart} : la liste des messages dans {@code data}, et
     * {@code metadata.mimeType} que l'extension exige pour la reconnaître. Tout le reste est du texte.
     */
    private static Map<String, Object> protocolArtifact(A2aTask.Artifact art) {
        Map<String, Object> part = new LinkedHashMap<>();
        if (A2ui.MEDIA_TYPE.equals(art.mediaType())) {
            try {
                part.put("data", JSON.readValue(art.text(), List.class));
            }
            catch (JsonProcessingException ex) {
                throw new IllegalStateException("Vue A2UI stockée illisible", ex);
            }
            part.put("mediaType", A2ui.MEDIA_TYPE);
            part.put("metadata", Map.of("mimeType", A2ui.MEDIA_TYPE));
        }
        else {
            part.put("text", art.text());
            part.put("mediaType", art.mediaType() == null ? "text/plain" : art.mediaType());
        }
        return Map.of("artifactId", art.artifactId(), "name", art.name(), "parts", List.of(part));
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

    private static String majorMinor(String version) {
        String[] parts = version.trim().split("\\.");
        return parts.length >= 2 ? parts[0] + "." + parts[1] : version.trim();
    }

    private static Object extractId(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) return null;
        if (node.isNumber()) return node.numberValue();
        return node.asText();
    }

    private static RpcReply json(Map<String, Object> body) {
        return new RpcReply.Json(body);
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
