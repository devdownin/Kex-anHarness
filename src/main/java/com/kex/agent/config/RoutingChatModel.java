// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.web.client.RestClientResponseException;
import reactor.core.publisher.Flux;

/**
 * One provider attempt per model turn. Spring AI 2 executes tools in ToolCallingAdvisor,
 * outside this boundary: failover never replays the conversation or an executed tool.
 */
public final class RoutingChatModel implements ChatModel {

    public static final String TASK_CONTEXT_KEY = "kex.model-task";
    public static final String DECISION_CONTEXT_KEY = "kex.model-decision";
    private static final String BREAKER_PREFIX = "kex-model-";
    private static final Logger log = LoggerFactory.getLogger(RoutingChatModel.class);

    private final LlmRoutingProperties properties;
    private final Map<String, ChatModel> models;
    private final Map<String, CircuitBreaker> circuitBreakers;
    private final MeterRegistry meters;

    RoutingChatModel(LlmRoutingProperties properties, Map<String, ChatModel> models) {
        this(properties, models, null, null);
    }

    RoutingChatModel(LlmRoutingProperties properties, Map<String, ChatModel> models,
                     CircuitBreakerRegistry circuitBreakerRegistry, MeterRegistry meters) {
        this.properties = properties;
        this.models = Map.copyOf(models);
        this.meters = meters;
        if (circuitBreakerRegistry == null) {
            this.circuitBreakers = Map.of();
        }
        else {
            CircuitBreakerConfig shared = circuitBreakerRegistry.getConfiguration("agent-model")
                    .orElse(circuitBreakerRegistry.getDefaultConfig());
            Map<String, CircuitBreaker> breakers = new LinkedHashMap<>();
            this.models.keySet().forEach(name -> breakers.put(name,
                    circuitBreakerRegistry.circuitBreaker(BREAKER_PREFIX + name, shared)));
            this.circuitBreakers = Map.copyOf(breakers);
        }
    }

    /** État courant du disjoncteur de chaque destination, pour la vue d'administration Modèle. */
    public Map<String, String> endpointCircuitStates() {
        if (circuitBreakers.isEmpty()) {
            return Map.of();
        }
        Map<String, String> states = new LinkedHashMap<>();
        circuitBreakers.forEach((name, breaker) -> states.put(name, breaker.getState().name()));
        return Map.copyOf(states);
    }

    @Override
    public ChatOptions getOptions() {
        // Advertise both tool and structured-output support without leaking endpoint credentials
        // or pinning the primary model into the next provider's request options.
        return OpenAiChatOptions.builder().build();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        ResolvedRoute resolved = resolveRoute(prompt, false);
        List<String> eligible = resolved.candidates();
        for (int index = 0; index < eligible.size(); index++) {
            String name = eligible.get(index);
            CircuitBreaker breaker = circuitBreakers.get(name);
            try {
                ChatModel target = models.get(name);
                Prompt forwarded = forEndpoint(prompt, name);
                ChatResponse response = breaker != null
                        ? breaker.executeSupplier(() -> target.call(forwarded))
                        : target.call(forwarded);
                boolean fallback = index > 0;
                recordDecision(prompt, resolved, name, fallback);
                recordMetric(name, resolved.resolvedTask(), fallback ? "fallback_success" : "success");
                return response;
            }
            catch (RuntimeException failure) {
                recordMetric(name, resolved.resolvedTask(), isCircuitOpen(failure) ? "circuit_open" : "error");
                if (index + 1 == eligible.size() || !eligible(failure)) throw failure;
                log.warn("Model endpoint {} unavailable ({}); trying {}",
                        name, failure.getClass().getSimpleName(), eligible.get(index + 1));
            }
        }
        throw new IllegalStateException("No model route configured");
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> {
            ResolvedRoute resolved = resolveRoute(prompt, true);
            return streamAttempt(prompt, resolved, 0);
        });
    }

    private Flux<ChatResponse> streamAttempt(Prompt prompt, ResolvedRoute resolved, int index) {
        List<String> route = resolved.candidates();
        AtomicBoolean emitted = new AtomicBoolean();
        AtomicBoolean decided = new AtomicBoolean();
        String name = route.get(index);
        CircuitBreaker breaker = circuitBreakers.get(name);
        Flux<ChatResponse> call = Flux.defer(() -> models.get(name).stream(forEndpoint(prompt, name)));
        if (breaker != null) {
            call = call.transformDeferred(CircuitBreakerOperator.of(breaker));
        }
        return call.doOnNext(response -> {
            emitted.set(true);
            if (decided.compareAndSet(false, true)) {
                boolean fallback = index > 0;
                recordDecision(prompt, resolved, name, fallback);
                recordMetric(name, resolved.resolvedTask(), fallback ? "fallback_success" : "success");
            }
        }).doOnComplete(() -> {
            if (decided.compareAndSet(false, true)) {
                boolean fallback = index > 0;
                recordDecision(prompt, resolved, name, fallback);
                recordMetric(name, resolved.resolvedTask(), fallback ? "fallback_success" : "success");
            }
        }).onErrorResume(failure -> {
            recordMetric(name, resolved.resolvedTask(), isCircuitOpen(failure) ? "circuit_open" : "error");
            // Even an empty metadata chunk prevents fallback: subscribers may already
            // have observed it. Per-subscription state also prevents cross-request races.
            if (emitted.get() || index + 1 == route.size() || !eligible(failure)) {
                return Flux.error(failure);
            }
            log.warn("Streaming model endpoint {} unavailable ({}); trying {}",
                    name, failure.getClass().getSimpleName(), route.get(index + 1));
            return streamAttempt(prompt, resolved, index + 1);
        });
    }

    private record ResolvedRoute(String requestedTask, LlmRoutingProperties.Task resolvedTask,
                                 List<String> candidates, List<String> skipped) {
    }

    private ResolvedRoute resolveRoute(Prompt prompt, boolean streaming) {
        Object requestedObj = prompt.getOptions() instanceof ToolCallingChatOptions options
                && options.getToolContext() != null ? options.getToolContext().get(TASK_CONTEXT_KEY) : null;
        String requested = requestedObj == null ? null : requestedObj.toString().strip();
        LlmRoutingProperties.Task task = LlmRoutingProperties.Task.parseOrDefault(requested);
        if (requested != null && !requested.isBlank()
                && !task.name().equalsIgnoreCase(requested)) {
            log.warn("Profil de tâche inconnu « {} » ; repli contrôlé vers {}", requested, task);
        }
        List<String> configured = properties.route(task);
        if (configured == null || configured.isEmpty()) {
            throw new IllegalStateException("No model route configured for task " + task);
        }
        boolean needsTools = prompt.getOptions() instanceof ToolCallingChatOptions options
                && options.getToolCallbacks() != null && !options.getToolCallbacks().isEmpty();
        boolean needsStructured = prompt.getOptions() instanceof OpenAiChatOptions openAi
                && openAi.getResponseFormat() != null;

        List<String> eligible = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String name : configured) {
            LlmRoutingProperties.Endpoint ep = properties.endpoints().get(name);
            LlmRoutingProperties.Capabilities caps = ep == null || ep.capabilities() == null
                    ? LlmRoutingProperties.Capabilities.FULL : ep.capabilities();
            List<String> missing = new ArrayList<>();
            if (needsTools && !caps.toolCalling()) missing.add("toolCalling=false");
            if (needsStructured && !caps.structuredOutput()) missing.add("structuredOutput=false");
            if (streaming && !caps.streaming()) missing.add("streaming=false");
            if (missing.isEmpty()) {
                eligible.add(name);
            }
            else {
                skipped.add(name + " (" + String.join(", ", missing) + ")");
            }
        }
        if (eligible.isEmpty()) {
            throw new IllegalStateException("Aucun modèle éligible pour le profil " + task
                    + " ; candidats écartés : " + String.join(", ", skipped));
        }
        return new ResolvedRoute(requested, task, List.copyOf(eligible), List.copyOf(skipped));
    }

    private Prompt forEndpoint(Prompt prompt, String name) {
        ChatOptions original = prompt.getOptions();
        LlmRoutingProperties.Endpoint ep = properties.endpoints().get(name);
        // Options portables uniquement : copier l'objet propre à un fournisseur risquerait de
        // fuiter sa clé API, son URL ou son modèle sur la destination de secours. Les réglages de
        // génération, les outils et le format de sortie structurée sont en revanche conservés.
        var portable = OpenAiChatOptions.builder().model(ep.model());
        Integer requestedMax = original == null ? null : original.getMaxTokens();
        if (original instanceof OpenAiChatOptions openAi && openAi.getMaxCompletionTokens() != null && requestedMax == null) {
            requestedMax = openAi.getMaxCompletionTokens();
        }
        if (requestedMax != null) {
            portable.maxTokens(Math.min(requestedMax, ep.maxTokens()));
        }
        if (original != null) {
            if (original.getTemperature() != null) portable.temperature(original.getTemperature());
            if (original.getTopP() != null) portable.topP(original.getTopP());
            if (original.getStopSequences() != null) portable.stopSequences(original.getStopSequences());
        }
        if (original instanceof ToolCallingChatOptions tools) {
            portable.toolCallbacks(tools.getToolCallbacks()).toolContext(tools.getToolContext());
        }
        if (original instanceof OpenAiChatOptions openAi && openAi.getResponseFormat() != null) {
            portable.responseFormat(openAi.getResponseFormat());
        }
        if (!ep.extraBody().isEmpty()) {
            portable.extraBody(ep.extraBody());
        }
        return new Prompt(prompt.getInstructions(), portable.build());
    }

    @SuppressWarnings("unchecked")
    private void recordDecision(Prompt prompt, ResolvedRoute resolved, String endpointName, boolean fallbackUsed) {
        if (!(prompt.getOptions() instanceof ToolCallingChatOptions options) || options.getToolContext() == null) {
            return;
        }
        Object slot = options.getToolContext().get(DECISION_CONTEXT_KEY);
        if (slot instanceof AtomicReference<?> ref) {
            LlmRoutingProperties.Endpoint ep = properties.endpoints().get(endpointName);
            String reason;
            if (fallbackUsed && !resolved.skipped().isEmpty()) {
                reason = "Bascule sur " + endpointName + " ; écartés par capacités : "
                        + String.join(", ", resolved.skipped());
            }
            else if (fallbackUsed) {
                reason = "Bascule après erreur transport/disjoncteur sur le candidat précédent";
            }
            else if (!resolved.skipped().isEmpty()) {
                reason = "Route filtrée par capacités (écartés : " + String.join(", ", resolved.skipped()) + ")";
            }
            else {
                reason = "Route nominale " + resolved.resolvedTask().name();
            }
            RoutingDecision decision = new RoutingDecision(
                    resolved.requestedTask(),
                    resolved.resolvedTask().name(),
                    endpointName,
                    ep == null ? null : ep.provider().name(),
                    ep == null ? null : ep.model(),
                    fallbackUsed,
                    resolved.skipped(),
                    reason);
            ((AtomicReference<RoutingDecision>) ref).set(decision);
        }
    }

    private void recordMetric(String endpoint, LlmRoutingProperties.Task task, String outcome) {
        if (meters != null) {
            meters.counter("kex.model.calls", "endpoint", endpoint, "task", task.name(), "outcome", outcome).increment();
        }
    }

    private static boolean isCircuitOpen(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof CallNotPermittedException) return true;
        }
        return false;
    }

    static boolean eligible(Throwable failure) {
        if (Thread.currentThread().isInterrupted()) return false;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean transportFailure = false;
        for (Throwable cause = failure; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof CancellationException || cause instanceof InterruptedException) return false;
            if (cause instanceof CallNotPermittedException) return true;
            if (cause instanceof OpenAIServiceException service) return retryableStatus(service.statusCode());
            if (cause instanceof AnthropicServiceException service) return retryableStatus(service.statusCode());
            if (cause instanceof RestClientResponseException service) return retryableStatus(service.getStatusCode().value());
            if (cause instanceof OpenAIIoException || cause instanceof AnthropicIoException
                    || cause instanceof ConnectException || cause instanceof SocketTimeoutException
                    || cause instanceof HttpTimeoutException || cause instanceof UnknownHostException) {
                transportFailure = true;
            }
        }
        return transportFailure;
    }

    private static boolean retryableStatus(int status) {
        return status == 429 || status >= 500 && status <= 599;
    }
}
