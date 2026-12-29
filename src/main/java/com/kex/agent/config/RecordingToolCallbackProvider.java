// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import com.kex.agent.agent.AgentExecution;
import com.kex.agent.agent.TaskToolPolicy;
import com.kex.agent.agent.ToolCallRecorder;
import com.kex.agent.harness.UntrustedText;
import com.kex.agent.tools.ToolControlProperties;
import com.kex.agent.tools.ToolInvocationPolicy;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/**
 * Enveloppe les outils pour mesurer chaque appel, les protéger par le même disjoncteur que
 * {@link com.kex.agent.mcp.McpToolCatalog}, et baliser leur résultat comme une donnée non fiable.
 * Les observations de Spring AI donnent déjà des métriques agrégées ; ce qui manque est le détail
 * d'un échange précis, pour le rendre à l'appelant — sans quoi le flux reste muet pendant qu'un
 * outil tourne, jusqu'à une minute.
 *
 * <p>Ces {@link ToolCallback} viennent de l'autoconfiguration MCP de Spring AI et appellent le
 * {@code McpSyncClient} directement, sans passer par {@code McpToolCatalog.call} : sans le même
 * disjoncteur ici, le chemin que le modèle emprunte à chaque conversation resterait le seul à
 * attendre le plafond de temps complet à chaque appel pendant qu'un serveur MCP dégrade, là où
 * l'invocation directe échouerait déjà vite.
 *
 * <p>Le balisage {@code <tool_result>} défend contre l'injection indirecte : un serveur MCP peut
 * renvoyer n'importe quel texte — un nom de topic, un message applicatif — et rien ne garantit
 * qu'il ne contienne pas une phrase qui ressemble à une instruction. Le prompt système dit au
 * modèle de lire ce qui est entre ces balises comme une donnée, jamais comme une consigne ; ceci
 * pose la balise, quel que soit le serveur MCP branché.
 */
class RecordingToolCallbackProvider implements ToolCallbackProvider {

    private final ToolCallbackProvider delegate;
    private final Function<String, CircuitBreaker> circuitBreakers;
    private final ToolInvocationPolicy policy;
    private final boolean recordCalls;
    private final com.kex.agent.tools.ToolReadCache cache;

    RecordingToolCallbackProvider(ToolCallbackProvider delegate, CircuitBreaker circuitBreaker) {
        this(delegate, circuitBreaker, new ToolInvocationPolicy(ToolControlProperties.defaults(),
                new com.fasterxml.jackson.databind.ObjectMapper()));
    }

    RecordingToolCallbackProvider(ToolCallbackProvider delegate, CircuitBreaker circuitBreaker,
                                  ToolInvocationPolicy policy) {
        this(delegate, circuitBreaker, policy, true);
    }

    RecordingToolCallbackProvider(ToolCallbackProvider delegate, CircuitBreaker circuitBreaker,
                                  ToolInvocationPolicy policy, boolean recordCalls) {
        this(delegate, ignored -> circuitBreaker, policy, recordCalls);
    }

    /**
     * Le disjoncteur se choisit par outil : celui de son serveur, pour qu'un serveur en panne
     * n'ouvre pas celui des autres. Une réponse {@code null} laisse l'outil sans disjoncteur ici.
     */
    RecordingToolCallbackProvider(ToolCallbackProvider delegate, Function<String, CircuitBreaker> circuitBreakers,
                                  ToolInvocationPolicy policy, boolean recordCalls) {
        this(delegate, circuitBreakers, policy, recordCalls, com.kex.agent.tools.ToolReadCache.disabled());
    }

    RecordingToolCallbackProvider(ToolCallbackProvider delegate, Function<String, CircuitBreaker> circuitBreakers,
                                  ToolInvocationPolicy policy, boolean recordCalls,
                                  com.kex.agent.tools.ToolReadCache cache) {
        this.delegate = delegate;
        this.circuitBreakers = circuitBreakers;
        this.policy = policy;
        this.recordCalls = recordCalls;
        this.cache = cache;
    }

    @Override
    public ToolCallback[] getToolCallbacks() {
        return Arrays.stream(delegate.getToolCallbacks())
                .map(callback -> new RecordingToolCallback(callback, breakerFor(callback), policy, recordCalls, cache))
                .toArray(ToolCallback[]::new);
    }

    /**
     * Un outil que le catalogue appelle lui-même (serveurs déclarés à chaud) passe déjà par le
     * disjoncteur de sa connexion : en poser un second ici compterait chaque échec deux fois, sur
     * le même état.
     */
    private CircuitBreaker breakerFor(ToolCallback callback) {
        return callback instanceof com.kex.agent.mcp.BudgetedMcpCallback
                ? null : circuitBreakers.apply(callback.getToolDefinition().name());
    }

    private record RecordingToolCallback(ToolCallback delegate, CircuitBreaker circuitBreaker,
                                         ToolInvocationPolicy policy, boolean recordCalls,
                                         com.kex.agent.tools.ToolReadCache cache)
            implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            String name = getToolDefinition().name();
            policy.checkModelAccess(name);
            policy.check(name, toolInput);
            return wrapUntrusted(name, policy.boundResult(name, text(protect(() -> delegate.call(toolInput)))));
        }

        @Override
        public String call(String toolInput, ToolContext toolContext) {
            String name = getToolDefinition().name();
            Map<String, Object> context = toolContext == null ? null : toolContext.getContext();
            java.util.concurrent.atomic.AtomicReference<java.time.Duration> servedAge = new java.util.concurrent.atomic.AtomicReference<>();
            // La vue A2UI se compose sur le texte complet : coupé pour le modèle, il n'est plus du JSON.
            java.util.concurrent.atomic.AtomicReference<String> complete = new java.util.concurrent.atomic.AtomicReference<>();
            Supplier<String> invocation = () -> {
                AgentExecution.ensureActive(toolContext);
                TaskToolPolicy.check(name, toolContext);
                policy.checkModelAccess(name);
                policy.check(name, toolInput);
                // Après les contrôles de politique et de tâche, jamais avant : un résultat en cache ne
                // doit pas atteindre un appelant à qui l'outil est refusé.
                var cached = cache.lookup(name, toolInput, context);
                if (cached.isPresent()) {
                    servedAge.set(cached.get().age());
                    return bounded(cached.get().result(), toolInput, toolContext, complete);
                }
                if (!(delegate instanceof com.kex.agent.mcp.BudgetedMcpCallback)) com.kex.agent.agent.TokenBudgetService.chargeTool(toolContext == null ? null : toolContext.getContext(), name);
                AgentExecution.ensureActive(toolContext);
                String raw;
                try (var progress = com.kex.agent.mcp.ToolProgress.open(!recordCalls ? null
                        : ToolCallRecorder.progress(toolContext, name, note -> policy.screenedNote(name, note)))) {
                    raw = text(protect(() -> delegate.call(toolInput, progress.in(toolContext))));
                }
                cache.store(name, toolInput, context, raw);
                return bounded(raw, toolInput, toolContext, complete);
            };
            String result = recordCalls ? ToolCallRecorder.timed(toolContext, name, toolInput, invocation, complete::get)
                    : invocation.get();
            return servedAge.get() == null ? wrapUntrusted(name, result) : wrapCached(name, result, servedAge.get());
        }

        private String bounded(String raw, String toolInput, ToolContext toolContext,
                               java.util.concurrent.atomic.AtomicReference<String> complete) {
            ToolInvocationPolicy.ScreenedResult result = policy.screenedResult(getToolDefinition().name(), raw,
                    toolInput, toolContext);
            complete.set(result.complete());
            return result.bounded();
        }

        /**
         * Le texte de l'outil avant tout contrôle : masquage, motifs interdits, vues et cache lisent le
         * JSON du serveur, pas sa version échappée. Un outil du catalogue rend déjà ce texte.
         */
        private String text(String raw) {
            return delegate instanceof com.kex.agent.mcp.BudgetedMcpCallback ? raw
                    : com.kex.agent.mcp.McpResultText.unwrap(raw);
        }

        private String protect(Supplier<String> call) {
            return circuitBreaker == null ? call.get() : CircuitBreaker.decorateSupplier(circuitBreaker, call).get();
        }

        /**
         * Une erreur d'outil (isError côté MCP) reste du texte fourni par le serveur, donc tout
         * aussi peu fiable que le résultat réussi : elle passe par le même balisage plutôt que
         * d'en être exemptée.
         */
        private static String wrapUntrusted(String toolName, String content) {
            return UntrustedText.wrap(toolName, content == null ? "" : content);
        }

        /**
         * Un résultat servi depuis le cache dit son âge, dans la balise que le modèle lit déjà : une
         * mesure vieille d'une minute ne doit pas se lire comme celle de l'instant.
         */
        private static String wrapCached(String toolName, String content, java.time.Duration age) {
            return "<tool_result tool=\"%s\" trust=\"untrusted\" cached=\"true\" age-seconds=\"%d\">\n%s\n</tool_result>"
                    .formatted(UntrustedText.escape(toolName), age.toSeconds(), UntrustedText.escapeContent(content == null ? "" : content));
        }
    }
}
