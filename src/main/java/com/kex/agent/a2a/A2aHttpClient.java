// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

/**
 * Client A2A v1.0.1 natif sur {@link HttpClient} (JSON-RPC 2.0 sur HTTP).
 *
 * <p>Garanties P0 : zéro redirection automatique (anti-contournement SSRF), plafond strict de
 * taille de réponse, disjoncteur Resilience4j dédié par agent ({@code a2a-agent-<id>}), vérification
 * d'approbation et propagation des en-têtes anti-boucles.
 */
public final class A2aHttpClient implements A2aClient {

    private static final String AGENT_CARD_PATH = "/.well-known/agent-card.json";

    private final A2aClientProperties properties;
    private final A2aEndpointValidator validator;
    private final CircuitBreakerRegistry circuitBreakers;
    private final ObjectMapper json;
    private final A2aMetrics metrics;
    private final HttpClient http;

    public A2aHttpClient(A2aClientProperties properties,
                         A2aEndpointValidator validator,
                         CircuitBreakerRegistry circuitBreakers,
                         ObjectMapper json) {
        this(properties, validator, circuitBreakers, json, A2aMetrics.noop());
    }

    public A2aHttpClient(A2aClientProperties properties,
                         A2aEndpointValidator validator,
                         CircuitBreakerRegistry circuitBreakers,
                         ObjectMapper json,
                         A2aMetrics metrics) {
        this.properties = properties;
        this.validator = validator;
        this.circuitBreakers = circuitBreakers;
        this.json = json;
        this.metrics = metrics != null ? metrics : A2aMetrics.noop();
        // NEVER : une redirection 302 vers 169.254.169.254 ou localhost ne doit jamais contourner
        // la validation SSRF appliquée à l'URL d'origine.
        this.http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(properties.requestTimeout())
                .build();
    }

    @Override
    public A2aAgentCard fetchAgentCard(URI baseEndpoint, String bearerToken) {
        URI safeBase = validator.validate(baseEndpoint);
        URI cardUri = resolveCardUri(safeBase);
        validator.validate(cardUri);

        HttpRequest.Builder req = HttpRequest.newBuilder(cardUri)
                .timeout(properties.requestTimeout())
                .header("Accept", "application/json")
                .GET();
        if (bearerToken != null && !bearerToken.isBlank()) {
            req.header("Authorization", "Bearer " + bearerToken.trim());
        }
        String body = executeRaw(req.build(), "agent-card");
        try {
            A2aAgentCard card = json.readValue(body, A2aAgentCard.class).validated();
            // Valider aussi l'URL JSON-RPC déclarée dans la carte contre le SSRF.
            validator.validate(card.jsonRpcEndpoint());
            return card;
        }
        catch (IOException ex) {
            throw new A2aProtocolException("Agent Card A2A illisible ou invalide", ex);
        }
    }

    @Override
    public A2aTask sendMessage(A2aAgentRecord agent, String message, String contextId, A2aDelegationContext delegation) {
        requireCallable(agent);
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Le message A2A ne peut pas être vide");
        }
        A2aDelegationContext effective = delegation == null
                ? A2aDelegationContext.root(properties.selfAgentId(), properties.maxDepth())
                : delegation;
        A2aDelegationContext outbound = effective.nextHop(properties.selfAgentId(), agent.id());

        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("messageId", UUID.randomUUID().toString());
        msg.put("role", "ROLE_USER");
        msg.put("parts", List.of(Map.of("text", message)));
        if (contextId != null && !contextId.isBlank()) {
            msg.put("contextId", contextId);
        }
        Map<String, Object> params = Map.of("message", msg);
        JsonNode result = callJsonRpc(agent, "message/send", params, outbound.toHeaders());
        return parseTask(result, agent.id());
    }

    @Override
    public A2aTask streamMessage(A2aAgentRecord agent, String message, String contextId,
                                 A2aDelegationContext delegation, Consumer<A2aStreamEvent> listener) {
        requireCallable(agent);
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Le message A2A ne peut pas être vide");
        }
        if (agent.agentCard() != null && agent.agentCard().capabilities() != null
                && !agent.agentCard().capabilities().streaming()) {
            return fallbackStream(agent, message, contextId, delegation, listener);
        }

        A2aDelegationContext effective = delegation == null
                ? A2aDelegationContext.root(properties.selfAgentId(), properties.maxDepth())
                : delegation;
        A2aDelegationContext outbound = effective.nextHop(properties.selfAgentId(), agent.id());

        URI rpcUri = agent.agentCard() != null
                ? validator.validate(agent.agentCard().jsonRpcEndpoint())
                : validator.validate(agent.endpoint());
        URI streamUri = resolveStreamUri(rpcUri);
        validator.validate(streamUri);

        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("messageId", UUID.randomUUID().toString());
        msg.put("role", "ROLE_USER");
        msg.put("parts", List.of(Map.of("text", message)));
        if (contextId != null && !contextId.isBlank()) {
            msg.put("contextId", contextId);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jsonrpc", "2.0");
        payload.put("id", UUID.randomUUID().toString());
        payload.put("method", "message/stream");
        payload.put("params", Map.of("message", msg));

        String requestBody;
        try {
            requestBody = json.writeValueAsString(payload);
        }
        catch (IOException ex) {
            throw new A2aProtocolException("Impossible de sérialiser la requête SSE A2A", ex);
        }

        HttpRequest.Builder req = HttpRequest.newBuilder(streamUri)
                .timeout(properties.requestTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8));
        if (agent.bearerToken() != null && !agent.bearerToken().isBlank()) {
            req.header("Authorization", "Bearer " + agent.bearerToken().trim());
        }
        outbound.toHeaders().forEach(req::header);

        CircuitBreaker breaker = circuitBreakers.circuitBreaker("a2a-agent-" + agent.id());
        try {
            A2aTask streamed = CircuitBreaker.decorateSupplier(breaker,
                    () -> executeStream(req.build(), agent.id(), contextId, listener)).get();
            if (streamed == null) {
                return fallbackStream(agent, message, contextId, delegation, listener);
            }
            return streamed;
        }
        catch (CallNotPermittedException ex) {
            throw new A2aUnavailableException("Disjoncteur ouvert pour l'agent A2A '" + agent.id() + "'", ex);
        }
    }

    private A2aTask fallbackStream(A2aAgentRecord agent, String message, String contextId,
                                   A2aDelegationContext delegation, Consumer<A2aStreamEvent> listener) {
        A2aTask task = sendMessage(agent, message, contextId, delegation);
        if (listener != null) {
            listener.accept(new A2aStreamEvent(task.id(), task.state(), task.statusMessage(),
                    true, task.observedAt(), task.remoteAgentId()));
        }
        return task;
    }

    private A2aTask executeStream(HttpRequest request, String remoteAgentId, String contextId,
                                  Consumer<A2aStreamEvent> listener) {
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status == 404 || status == 405) {
                response.body().close();
                return null;
            }
            if (status >= 300 && status < 400) {
                response.body().close();
                throw new A2aSecurityException("Redirection HTTP refusée (" + status + ") pour l'agent A2A : " + remoteAgentId);
            }
            if (status == 401 || status == 403) {
                response.body().close();
                throw new A2aSecurityException("Accès refusé (HTTP " + status + ") par l'agent A2A : " + remoteAgentId);
            }
            if (status >= 500) {
                response.body().close();
                throw new A2aUnavailableException("Agent A2A indisponible (HTTP " + status + ") : " + remoteAgentId);
            }
            if (status < 200 || status >= 300) {
                response.body().close();
                throw new A2aProtocolException("Réponse HTTP SSE inattendue (" + status + ") de l'agent A2A : " + remoteAgentId);
            }
            InputStream body = response.body();
            try (ReadDeadline deadline = ReadDeadline.arm(body, properties.streamTimeout())) {
                try {
                    return readSseEvents(body, remoteAgentId, contextId, listener);
                }
                catch (IOException ex) {
                    if (deadline.expired()) {
                        throw new A2aUnavailableException("Flux SSE A2A au-delà de la durée autorisée ("
                                + properties.streamTimeout() + ") : " + remoteAgentId, ex);
                    }
                    throw ex;
                }
            }
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new A2aUnavailableException("Flux SSE A2A interrompu : " + remoteAgentId, ex);
        }
        catch (IOException ex) {
            throw new A2aUnavailableException("Agent A2A injoignable en flux SSE : " + remoteAgentId, ex);
        }
    }

    private A2aTask readSseEvents(InputStream body, String remoteAgentId, String contextId,
                                  Consumer<A2aStreamEvent> listener) throws IOException {
        int maxBytes = properties.maxResponseBytes();
        String lastTaskId = "";
        A2aTaskState lastState = A2aTaskState.TASK_STATE_WORKING;
        String lastObservedAt = Instant.now().toString();
        StringBuilder accumulated = new StringBuilder();
        StringBuilder eventData = new StringBuilder();

        // Le plafond est compté sur les octets reçus, pas sur les lignes lues : readLine() accumule
        // une ligne entière avant de la rendre, et une ligne sans fin aurait épuisé la mémoire avant
        // tout contrôle.
        InputStream bounded = new BoundedInputStream(body, maxBytes,
                () -> new A2aProtocolException("Flux SSE A2A au-delà de la limite autorisée (" + maxBytes + " octets)"));
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(bounded, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (!eventData.isEmpty()) {
                        A2aStreamEvent parsed = parseSsePayload(eventData.toString(), remoteAgentId);
                        eventData.setLength(0);
                        if (parsed != null) {
                            if (!parsed.taskId().isBlank()) lastTaskId = parsed.taskId();
                            if (parsed.state() != A2aTaskState.TASK_STATE_UNSPECIFIED) lastState = parsed.state();
                            if (!parsed.observedAt().isBlank()) lastObservedAt = parsed.observedAt();
                            if (!parsed.chunk().isEmpty() && !parsed.terminal()) {
                                accumulated.append(parsed.chunk());
                            }
                            else if (!parsed.chunk().isEmpty() && accumulated.isEmpty()) {
                                accumulated.append(parsed.chunk());
                            }
                            if (listener != null) listener.accept(parsed);
                        }
                    }
                    continue;
                }
                if (line.startsWith("data:")) {
                    if (!eventData.isEmpty()) eventData.append('\n');
                    eventData.append(line.substring(5).trim());
                }
            }
        }
        if (!eventData.isEmpty()) {
            A2aStreamEvent parsed = parseSsePayload(eventData.toString(), remoteAgentId);
            if (parsed != null) {
                if (!parsed.taskId().isBlank()) lastTaskId = parsed.taskId();
                if (parsed.state() != A2aTaskState.TASK_STATE_UNSPECIFIED) lastState = parsed.state();
                if (!parsed.observedAt().isBlank()) lastObservedAt = parsed.observedAt();
                if (!parsed.chunk().isEmpty() && accumulated.isEmpty()) {
                    accumulated.append(parsed.chunk());
                }
                if (listener != null) listener.accept(parsed);
            }
        }

        String text = accumulated.toString();
        List<A2aTask.Artifact> artifacts = text.isEmpty()
                ? List.of()
                : List.of(new A2aTask.Artifact("art-" + lastTaskId, "response", "text/markdown", text));
        return new A2aTask(lastTaskId, contextId, lastState, text, artifacts, lastObservedAt, remoteAgentId);
    }

    private A2aStreamEvent parseSsePayload(String raw, String remoteAgentId) {
        try {
            JsonNode root = json.readTree(raw);
            if (root.has("error") && !root.get("error").isNull()) {
                String message = root.path("error").path("message").asText("Erreur SSE A2A");
                int code = root.path("error").path("code").asInt(0);
                throw new A2aProtocolException("Erreur SSE A2A (" + code + ") : " + message);
            }
            JsonNode result = root.has("result") ? root.get("result") : root;
            if (result == null || result.isNull()) return null;
            String taskId = result.path("taskId").asText(result.path("id").asText(""));
            JsonNode statusNode = result.path("status");
            A2aTaskState state = A2aTaskState.fromProtocol(statusNode.path("state").asText(null));
            String observedAt = statusNode.path("timestamp").asText(Instant.now().toString());
            boolean terminal = result.path("final").asBoolean(state.isTerminal());
            String chunk = "";
            if (result.has("artifact") && result.get("artifact").isObject()) {
                chunk = extractPartsText(result.path("artifact").path("parts"));
            }
            else if (statusNode.has("message")) {
                chunk = extractMessageText(statusNode.path("message"));
            }
            return new A2aStreamEvent(taskId, state, chunk, terminal, observedAt, remoteAgentId);
        }
        catch (IOException ex) {
            throw new A2aProtocolException("Événement SSE A2A illisible", ex);
        }
    }

    private static URI resolveStreamUri(URI rpcUri) {
        String raw = rpcUri.toString();
        if (raw.endsWith("/stream")) return rpcUri;
        return URI.create(raw.endsWith("/") ? raw + "stream" : raw + "/stream");
    }

    @Override
    public A2aTask getTask(A2aAgentRecord agent, String taskId) {
        requireCallable(agent);
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("Identifiant de tâche A2A requis");
        }
        JsonNode result = callJsonRpc(agent, "tasks/get", Map.of("id", taskId.trim()), Map.of());
        return parseTask(result, agent.id());
    }

    @Override
    public A2aTask cancelTask(A2aAgentRecord agent, String taskId) {
        requireCallable(agent);
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("Identifiant de tâche A2A requis");
        }
        JsonNode result = callJsonRpc(agent, "tasks/cancel", Map.of("id", taskId.trim()), Map.of());
        return parseTask(result, agent.id());
    }

    private void requireCallable(A2aAgentRecord agent) {
        if (agent == null) throw new IllegalArgumentException("Agent A2A requis");
        if (!agent.approved()) {
            throw new A2aSecurityException("Agent A2A non approuvé : '" + agent.id() + "'");
        }
        if (!agent.enabled()) {
            throw new A2aSecurityException("Agent A2A désactivé : '" + agent.id() + "'");
        }
    }

    private JsonNode callJsonRpc(A2aAgentRecord agent, String method, Map<String, Object> params,
                                 Map<String, String> extraHeaders) {
        URI rpcUri = agent.agentCard() != null
                ? validator.validate(agent.agentCard().jsonRpcEndpoint())
                : validator.validate(agent.endpoint());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jsonrpc", "2.0");
        payload.put("id", UUID.randomUUID().toString());
        payload.put("method", method);
        payload.put("params", params);

        String requestBody;
        try {
            requestBody = json.writeValueAsString(payload);
        }
        catch (IOException ex) {
            throw new A2aProtocolException("Impossible de sérialiser la requête JSON-RPC A2A", ex);
        }

        HttpRequest.Builder req = HttpRequest.newBuilder(rpcUri)
                .timeout(properties.requestTimeout())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8));
        if (agent.bearerToken() != null && !agent.bearerToken().isBlank()) {
            req.header("Authorization", "Bearer " + agent.bearerToken().trim());
        }
        extraHeaders.forEach(req::header);

        CircuitBreaker breaker = circuitBreakers.circuitBreaker("a2a-agent-" + agent.id());
        long startNanos = System.nanoTime();
        String responseBody;
        try {
            responseBody = CircuitBreaker.decorateSupplier(breaker, () -> executeRaw(req.build(), agent.id())).get();
            metrics.recordClientCall(method, "ok", (System.nanoTime() - startNanos) / 1_000_000);
        }
        catch (CallNotPermittedException ex) {
            metrics.recordClientCall(method, "circuit_open", (System.nanoTime() - startNanos) / 1_000_000);
            throw new A2aUnavailableException("Disjoncteur ouvert pour l'agent A2A '" + agent.id() + "'", ex);
        }
        catch (RuntimeException ex) {
            metrics.recordClientCall(method, "error", (System.nanoTime() - startNanos) / 1_000_000);
            throw ex;
        }

        try {
            JsonNode root = json.readTree(responseBody);
            if (root.has("error") && !root.get("error").isNull()) {
                String message = root.path("error").path("message").asText("Erreur JSON-RPC A2A");
                int code = root.path("error").path("code").asInt(0);
                throw new A2aProtocolException("Erreur A2A (" + code + ") : " + message);
            }
            JsonNode result = root.get("result");
            if (result == null || result.isNull()) {
                throw new A2aProtocolException("Réponse JSON-RPC A2A sans champ 'result'");
            }
            return result;
        }
        catch (IOException ex) {
            throw new A2aProtocolException("Réponse JSON-RPC A2A illisible", ex);
        }
    }

    private String executeRaw(HttpRequest request, String targetLabel) {
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            byte[] bytes;
            InputStream body = response.body();
            try (ReadDeadline deadline = ReadDeadline.arm(body, properties.requestTimeout())) {
                try {
                    bytes = readBounded(body, properties.maxResponseBytes());
                }
                catch (IOException ex) {
                    if (deadline.expired()) {
                        throw new A2aUnavailableException("Réponse A2A non reçue dans le délai ("
                                + properties.requestTimeout() + ") : " + targetLabel, ex);
                    }
                    throw ex;
                }
            }
            if (status >= 300 && status < 400) {
                throw new A2aSecurityException("Redirection HTTP refusée (" + status + ") pour l'agent A2A : " + targetLabel);
            }
            if (status == 401 || status == 403) {
                throw new A2aSecurityException("Accès refusé (HTTP " + status + ") par l'agent A2A : " + targetLabel);
            }
            if (status >= 500) {
                throw new A2aUnavailableException("Agent A2A indisponible (HTTP " + status + ") : " + targetLabel);
            }
            if (status < 200 || status >= 300) {
                throw new A2aProtocolException("Réponse HTTP inattendue (" + status + ") de l'agent A2A : " + targetLabel);
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new A2aUnavailableException("Appel A2A interrompu : " + targetLabel, ex);
        }
        catch (IOException ex) {
            throw new A2aUnavailableException("Agent A2A injoignable : " + targetLabel, ex);
        }
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        try (InputStream stream = input) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new A2aProtocolException("Réponse A2A au-delà de la limite autorisée (" + maxBytes + " octets)");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static URI resolveCardUri(URI base) {
        String path = base.getPath();
        if (path != null && path.endsWith(AGENT_CARD_PATH)) {
            return base;
        }
        return base.resolve(AGENT_CARD_PATH);
    }

    private static A2aTask parseTask(JsonNode result, String remoteAgentId) {
        JsonNode taskNode = result.has("task") && result.get("task").isObject() ? result.get("task") : result;
        String id = taskNode.path("id").asText("");
        String contextId = taskNode.path("contextId").asText(null);
        JsonNode statusNode = taskNode.path("status");
        A2aTaskState state = A2aTaskState.fromProtocol(statusNode.path("state").asText(null));
        String statusMessage = extractMessageText(statusNode.path("message"));
        if (statusMessage.isEmpty() && result.has("message")) {
            statusMessage = extractMessageText(result.path("message"));
            if (state == A2aTaskState.TASK_STATE_UNSPECIFIED && !statusMessage.isEmpty()) {
                state = A2aTaskState.TASK_STATE_COMPLETED;
            }
        }
        List<A2aTask.Artifact> artifacts = new ArrayList<>();
        JsonNode artifactsNode = taskNode.path("artifacts");
        if (artifactsNode.isArray()) {
            for (JsonNode art : artifactsNode) {
                artifacts.add(new A2aTask.Artifact(
                        art.path("artifactId").asText(""),
                        art.path("name").asText(""),
                        art.path("mediaType").asText("text/plain"),
                        extractPartsText(art.path("parts"))));
            }
        }
        String observedAt = statusNode.path("timestamp").asText(Instant.now().toString());
        return new A2aTask(id, contextId, state, statusMessage, artifacts, observedAt, remoteAgentId);
    }

    private static String extractMessageText(JsonNode messageNode) {
        if (messageNode == null || messageNode.isMissingNode() || messageNode.isNull()) return "";
        if (messageNode.isTextual()) return messageNode.asText();
        return extractPartsText(messageNode.path("parts"));
    }

    private static String extractPartsText(JsonNode partsNode) {
        if (partsNode == null || !partsNode.isArray()) return "";
        List<String> texts = new ArrayList<>();
        for (JsonNode part : partsNode) {
            if (part.has("text") && part.get("text").isTextual()) {
                texts.add(part.get("text").asText());
            }
            else if (part.has("data") && !part.get("data").isNull()) {
                texts.add(part.get("data").toString());
            }
        }
        return String.join("\n", texts);
    }
}
