// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.kex.agent.agent.TokenBudgetService;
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
    /** Nom de l'endpoint qui a déjà répondu : un second avis se demande à un autre modèle que le sien. */
    public static final String AVOID_CONTEXT_KEY = "kex.model-avoid";
    /** Noms des modèles, et non des endpoints, dont le travail est à contredire : les autres passent devant. */
    public static final String AVOID_MODELS_CONTEXT_KEY = "kex.model-avoid-models";
    private static final String BREAKER_PREFIX = "kex-model-";
    private static final int MAX_SHADOW_SAMPLES = 50;
    static final int MAX_CONCURRENT_SHADOWS = 4;
    private static final Logger log = LoggerFactory.getLogger(RoutingChatModel.class);

    private final LlmRoutingProperties properties;
    private final Map<String, ChatModel> models;
    private final Map<String, CircuitBreaker> circuitBreakers;
    private final MeterRegistry meters;
    private final Deque<ShadowSample> shadowSamples = new ConcurrentLinkedDeque<>();
    private final java.util.concurrent.Semaphore shadowSlots = new java.util.concurrent.Semaphore(MAX_CONCURRENT_SHADOWS);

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
            // Une destination s'ouvre sur ce qui fait basculer (transport, 429, 5xx), pas sur ce
            // qu'elle refuse pour une seule requête : les exclusions de « agent-model » s'appliquent.
            CircuitBreakerConfig shared = CircuitBreakerConfig.from(circuitBreakerRegistry
                    .getConfiguration("agent-model").orElse(circuitBreakerRegistry.getDefaultConfig()))
                    .recordException(RoutingChatModel::providerUnavailable)
                    .build();
            Map<String, CircuitBreaker> breakers = new LinkedHashMap<>();
            this.models.keySet().forEach(name -> breakers.put(name,
                    circuitBreakerRegistry.circuitBreaker(BREAKER_PREFIX + name, shared)));
            this.circuitBreakers = Map.copyOf(breakers);
        }
    }

    /**
     * Le routeur sous les décorateurs que {@code BudgetConfig} pose sur le modèle principal
     * (compaction, budget), ou {@code null} s'il n'y en a pas.
     */
    public static RoutingChatModel find(ChatModel model) {
        for (int depth = 0; model != null && depth < 8; depth++) {
            if (model instanceof RoutingChatModel router) return router;
            if (model instanceof com.kex.agent.harness.ContextManagingChatModel managed) model = managed.delegate();
            else if (model instanceof BudgetedChatModel budgeted) model = budgeted.delegate();
            else return null;
        }
        return null;
    }

    /** Modèle servi par un endpoint déclaré, ou {@code null} s'il n'existe pas. */
    public String modelOf(String endpoint) {
        LlmRoutingProperties.Endpoint declared = properties.endpoints().get(endpoint);
        return declared == null ? null : declared.model();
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

    /** Derniers échantillons de replay asynchrone en mode shadow (Mode A, borné). */
    public List<ShadowSample> recentShadowSamples() {
        return List.copyOf(shadowSamples);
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
        long startNanos = System.nanoTime();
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
                recordMetric("kex.model.calls", name, resolved.resolvedTask(), fallback ? "fallback_success" : "success");
                long primaryLatency = Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
                maybeLaunchShadow(prompt, resolved.resolvedTask(), name, primaryLatency, responseLength(response));
                return response;
            }
            catch (RuntimeException failure) {
                recordMetric("kex.model.calls", name, resolved.resolvedTask(),
                        isCircuitOpen(failure) ? "circuit_open" : "error");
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
        java.util.concurrent.atomic.AtomicInteger chars = new java.util.concurrent.atomic.AtomicInteger();
        long startNanos = System.nanoTime();
        String name = route.get(index);
        CircuitBreaker breaker = circuitBreakers.get(name);
        Flux<ChatResponse> call = Flux.defer(() -> models.get(name).stream(forEndpoint(prompt, name)));
        if (breaker != null) {
            call = call.transformDeferred(CircuitBreakerOperator.of(breaker));
        }
        return call.doOnNext(response -> {
            emitted.set(true);
            chars.addAndGet(responseLength(response));
            if (decided.compareAndSet(false, true)) {
                boolean fallback = index > 0;
                recordDecision(prompt, resolved, name, fallback);
                recordMetric("kex.model.calls", name, resolved.resolvedTask(), fallback ? "fallback_success" : "success");
            }
        }).doOnComplete(() -> {
            if (decided.compareAndSet(false, true)) {
                boolean fallback = index > 0;
                recordDecision(prompt, resolved, name, fallback);
                recordMetric("kex.model.calls", name, resolved.resolvedTask(), fallback ? "fallback_success" : "success");
            }
            // Le chat passe par ici : sans ce rejeu, le shadow ne comparait que les appels
            // bloquants (supervision, assistant SQL) et jamais la conversation elle-même.
            maybeLaunchShadow(prompt, resolved.resolvedTask(), name,
                    Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L), chars.get());
        }).onErrorResume(failure -> {
            recordMetric("kex.model.calls", name, resolved.resolvedTask(),
                    isCircuitOpen(failure) ? "circuit_open" : "error");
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
                                 List<String> candidates, List<String> skipped, boolean canaryApplied) {
    }

    private ResolvedRoute resolveRoute(Prompt prompt, boolean streaming) {
        Map<String, Object> ctx = prompt.getOptions() instanceof ToolCallingChatOptions options
                && options.getToolContext() != null ? options.getToolContext() : Map.of();
        Object requestedObj = ctx.get(TASK_CONTEXT_KEY);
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

        boolean canaryApplied = false;
        LlmRoutingProperties.CanaryConfig canary = properties.canary();
        if (canary != null && canary.active() && (canary.tasks().isEmpty() || canary.tasks().contains(task))) {
            String owner = stringOrNull(ctx.get("kex.owner"));
            boolean tenantEligible = canary.tenants().isEmpty()
                    || (owner != null && canary.tenants().contains(owner));
            if (tenantEligible) {
                String convId = stringOrNull(ctx.get("kex.conversation-id"));
                String stickyKey = convId != null ? convId : (owner == null ? "anon" : owner) + ":" + task.name();
                if (canary.ratio() >= 1.0 || bucket(stickyKey) < canary.ratio()) {
                    List<String> reordered = new ArrayList<>();
                    reordered.add(canary.endpoint());
                    for (String existing : configured) {
                        if (!existing.equals(canary.endpoint())) {
                            reordered.add(existing);
                        }
                    }
                    configured = reordered;
                    canaryApplied = true;
                }
            }
        }

        String avoided = stringOrNull(ctx.get(AVOID_CONTEXT_KEY));
        if (avoided != null) configured = otherThan(avoided, configured);
        if (ctx.get(AVOID_MODELS_CONTEXT_KEY) instanceof java.util.Collection<?> authors && !authors.isEmpty()) {
            // Les auteurs restent en dernier recours : un contradicteur en panne ou sans sortie structurée
            // n'arrête pas un travail en série, et la décision dit quel modèle a répondu.
            java.util.Set<String> ordered = new java.util.LinkedHashSet<>(others(configured, name -> {
                LlmRoutingProperties.Endpoint endpoint = properties.endpoints().get(name);
                return endpoint != null && !authors.contains(endpoint.model());
            }));
            ordered.addAll(configured);
            configured = List.copyOf(ordered);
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
        return new ResolvedRoute(requested, task, List.copyOf(eligible), List.copyOf(skipped), canaryApplied);
    }

    /**
     * Les destinations d'un autre modèle que {@code avoided}, d'abord sur la route du profil, puis sur
     * celle de la conversation. Jamais un endpoint hors de ces deux routes : l'exploitant ne lui a pas
     * confié les conversations. À défaut, la route telle quelle — l'appelant lit dans la décision que
     * c'est le même modèle qui a répondu.
     */
    private List<String> otherThan(String avoided, List<String> route) {
        LlmRoutingProperties.Endpoint answered = properties.endpoints().get(avoided);
        List<String> others = others(route, name -> {
            LlmRoutingProperties.Endpoint endpoint = properties.endpoints().get(name);
            return !name.equals(avoided)
                    && (answered == null || endpoint == null || !java.util.Objects.equals(endpoint.model(), answered.model()));
        });
        return others.isEmpty() ? route : others;
    }

    private List<String> others(List<String> route, java.util.function.Predicate<String> other) {
        java.util.Set<String> candidates = new java.util.LinkedHashSet<>(route);
        List<String> chat = properties.route(LlmRoutingProperties.Task.CHAT);
        if (chat != null) candidates.addAll(chat);
        return candidates.stream().filter(other).toList();
    }

    private void maybeLaunchShadow(Prompt originalPrompt, LlmRoutingProperties.Task task,
                                   String primaryEndpoint, long primaryLatencyMillis, int primaryChars) {
        LlmRoutingProperties.ShadowConfig shadow = properties.shadow();
        if (shadow == null || !shadow.enabled() || shadow.endpoint() == null
                || shadow.endpoint().equals(primaryEndpoint) || !models.containsKey(shadow.endpoint())) {
            return;
        }
        if (!shadow.tasks().isEmpty() && !shadow.tasks().contains(task)) {
            return;
        }
        if (shadow.sampleRate() < 1.0 && ThreadLocalRandom.current().nextDouble() >= shadow.sampleRate()) {
            return;
        }
        String shadowEndpoint = shadow.endpoint();
        // Un fil virtuel par rejeu ne coûte rien ici, mais chacun est un appel facturé chez le
        // fournisseur candidat : au-delà du plafond, l'échantillon est sauté plutôt qu'empilé.
        if (!shadowSlots.tryAcquire()) {
            recordMetric("kex.model.shadow", shadowEndpoint, task, "skipped");
            return;
        }
        Thread.ofVirtual().name("kex-shadow-replay").start(() -> {
            long shadowStart = System.nanoTime();
            try {
                Prompt shadowPrompt = forShadowEndpoint(originalPrompt, shadowEndpoint);
                CircuitBreaker breaker = circuitBreakers.get(shadowEndpoint);
                ChatModel target = models.get(shadowEndpoint);
                ChatResponse shadowResponse = breaker != null
                        ? breaker.executeSupplier(() -> target.call(shadowPrompt))
                        : target.call(shadowPrompt);
                long shadowLatency = Math.max(0L, (System.nanoTime() - shadowStart) / 1_000_000L);
                recordShadowSample(new ShadowSample(Instant.now(), task.name(), primaryEndpoint, shadowEndpoint,
                        primaryLatencyMillis, shadowLatency, primaryChars, responseLength(shadowResponse), null));
                recordMetric("kex.model.shadow", shadowEndpoint, task, "ok");
            }
            catch (RuntimeException ex) {
                long shadowLatency = Math.max(0L, (System.nanoTime() - shadowStart) / 1_000_000L);
                recordShadowSample(new ShadowSample(Instant.now(), task.name(), primaryEndpoint, shadowEndpoint,
                        primaryLatencyMillis, shadowLatency, primaryChars, null, ex.getClass().getSimpleName()));
                recordMetric("kex.model.shadow", shadowEndpoint, task, "error");
                log.debug("Shadow replay failed on {}: {}", shadowEndpoint, ex.getMessage());
            }
            finally {
                shadowSlots.release();
            }
        });
    }

    private Prompt forShadowEndpoint(Prompt prompt, String shadowEndpoint) {
        ChatOptions original = prompt.getOptions();
        LlmRoutingProperties.Endpoint ep = properties.endpoints().get(shadowEndpoint);
        var portable = OpenAiChatOptions.builder().model(ep.model());
        Integer requestedMax = original == null ? null : original.getMaxTokens();
        if (requestedMax != null) {
            portable.maxTokens(Math.min(requestedMax, ep.maxTokens()));
        }
        if (original != null) {
            if (original.getTemperature() != null) portable.temperature(original.getTemperature());
            if (original.getTopP() != null) portable.topP(original.getTopP());
            if (original.getStopSequences() != null) portable.stopSequences(original.getStopSequences());
        }
        if (original instanceof OpenAiChatOptions openAi && openAi.getResponseFormat() != null) {
            portable.responseFormat(openAi.getResponseFormat());
        }
        if (!ep.extraBody().isEmpty()) {
            portable.extraBody(ep.extraBody());
        }
        // Aucun outil MCP ni budget locataire : le replay shadow Mode A observe uniquement le texte.
        portable.toolCallbacks(List.of());
        portable.toolContext(Map.of(
                "kex.owner", "kex-shadow",
                TokenBudgetService.TASK_KEY, "shadow-" + UUID.randomUUID()));
        return new Prompt(prompt.getInstructions(), portable.build());
    }

    private void recordShadowSample(ShadowSample sample) {
        shadowSamples.addFirst(sample);
        while (shadowSamples.size() > MAX_SHADOW_SAMPLES) {
            shadowSamples.pollLast();
        }
    }

    private static int responseLength(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return 0;
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? 0 : text.length();
    }

    private static double bucket(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            long value = 0;
            for (int i = 0; i < 8; i++) {
                value = (value << 8) | (digest[i] & 0xffL);
            }
            return (value & 0x7fff_ffff_ffff_ffffL) / (double) Long.MAX_VALUE;
        }
        catch (Exception ex) {
            return 0.0;
        }
    }

    private static String stringOrNull(Object value) {
        if (value == null) return null;
        String text = value.toString().strip();
        return text.isEmpty() ? null : text;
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
            StringBuilder reason = new StringBuilder();
            if (fallbackUsed) {
                reason.append("Bascule sur ").append(endpointName);
            }
            else if (resolved.canaryApplied() && endpointName.equals(properties.canary().endpoint())) {
                reason.append("Promotion canary sur ").append(endpointName);
            }
            else {
                reason.append("Route nominale ").append(resolved.resolvedTask().name());
            }
            if (!resolved.skipped().isEmpty()) {
                reason.append(" ; écartés par capacités : ").append(String.join(", ", resolved.skipped()));
            }
            RoutingDecision decision = new RoutingDecision(
                    resolved.requestedTask(),
                    resolved.resolvedTask().name(),
                    endpointName,
                    ep == null ? null : ep.provider().name(),
                    ep == null ? null : ep.model(),
                    fallbackUsed,
                    resolved.skipped(),
                    reason.toString(),
                    ep == null || ep.capabilities() == null ? null : ep.capabilities().maxContextTokens());
            ((AtomicReference<RoutingDecision>) ref).set(decision);
        }
    }

    private void recordMetric(String name, String endpoint, LlmRoutingProperties.Task task, String outcome) {
        if (meters != null) {
            meters.counter(name, "endpoint", endpoint, "task", task.name(), "outcome", outcome).increment();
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
        return providerUnavailable(failure);
    }

    /** Transport, 429 ou 5xx : la destination ne répond pas, une autre peut le faire. */
    static boolean providerUnavailable(Throwable failure) {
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
