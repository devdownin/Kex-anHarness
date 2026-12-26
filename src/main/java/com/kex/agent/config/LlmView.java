// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.List;
import java.util.Map;

/**
 * La configuration du modèle telle qu'elle est réellement appliquée, pas telle qu'elle est écrite
 * dans un fichier : c'est l'{@code Environment} résolu qui est lu, variables d'environnement et
 * profils compris. Un écran qui affiche le contenu d'un YAML ne dit rien de ce qui tourne.
 *
 * <p>Aucune clé n'y figure, jamais — seulement sa présence. La route est derrière le bearer de
 * l'API, mais un secret rendu à un écran finit dans une capture d'écran ou un ticket.
 *
 * @param label            nom lisible du fournisseur effectif — « OpenRouter » plutôt que
 *                         « openai », que rien ne distinguerait d'un appel direct à OpenAI
 * @param baseUrl          {@code null} quand l'appel part directement chez le fournisseur
 * @param gateway          un point d'accès compatible OpenAI autre qu'OpenAI lui-même : la console y
 *                         lit un catalogue de modèles ({@code /models}), qu'il soit hébergé ou local
 * @param local            ce point d'accès est sur cette machine ou ce réseau (boucle locale, adresse
 *                         privée, service Compose) : rien n'y transite par un tiers. Séparé de
 *                         {@code gateway}, qui disait les deux à la fois — un serveur local se voyait
 *                         ou annoncé comme un tiers, ou privé de son catalogue
 * @param apiKeyPresent    {@code null} quand le fournisseur n'est pas connu d'ici : un {@code false}
 *                         affirmerait « pas de clé » là où la phrase vraie est « pas su regarder »
 * @param apiKeyVariable   la variable d'environnement à poser, pas la propriété Spring : c'est
 *                         elle qu'on écrit dans un compose ou un shell
 * @param warnings         ce que cette configuration coûte ou risque, en clair
 * @param routing          détail des routes, capacités et disjoncteurs quand {@code kex.models.enabled=true}
 */
public record LlmView(String provider, String label, String model, String baseUrl, boolean gateway,
                      boolean local, Boolean apiKeyPresent, String apiKeyVariable, Integer maxTokens,
                      Double temperature, Integer maxToolCalls, String onToolLimitExceeded,
                      String requestTimeout, int maxHistoryMessages, boolean logInteractions,
                      String embeddingProvider, boolean knowledgeEnabled, String systemPrompt,
                      List<String> warnings, RoutingView routing) {

    public LlmView(String provider, String label, String model, String baseUrl, boolean gateway,
                   boolean local, Boolean apiKeyPresent, String apiKeyVariable, Integer maxTokens,
                   Double temperature, Integer maxToolCalls, String onToolLimitExceeded,
                   String requestTimeout, int maxHistoryMessages, boolean logInteractions,
                   String embeddingProvider, boolean knowledgeEnabled, String systemPrompt,
                   List<String> warnings) {
        this(provider, label, model, baseUrl, gateway, local, apiKeyPresent, apiKeyVariable, maxTokens,
                temperature, maxToolCalls, onToolLimitExceeded, requestTimeout, maxHistoryMessages,
                logInteractions, embeddingProvider, knowledgeEnabled, systemPrompt, warnings, null);
    }

    public record RoutingEndpointView(String name, String provider, String model, String baseUrl,
                                      boolean toolCalling, boolean structuredOutput, boolean streaming,
                                      Integer maxContextTokens, String circuitState, String tier) {
        public RoutingEndpointView(String name, String provider, String model, String baseUrl,
                                   boolean toolCalling, boolean structuredOutput, boolean streaming,
                                   Integer maxContextTokens, String circuitState) {
            this(name, provider, model, baseUrl, toolCalling, structuredOutput, streaming,
                    maxContextTokens, circuitState, LlmRoutingProperties.CapabilityTier.MID.name());
        }
    }

    public record ShadowView(boolean enabled, String endpoint, double sampleRate, List<String> tasks) {
        public ShadowView {
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
        }
    }

    public record CanaryView(boolean active, String endpoint, double ratio, List<String> tenants,
                             List<String> tasks) {
        public CanaryView {
            tenants = tenants == null ? List.of() : List.copyOf(tenants);
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
        }
    }

    public record RoutingView(boolean localOnly, List<String> allowedPrivateHosts,
                              Map<String, List<String>> routes, List<RoutingEndpointView> endpoints,
                              List<ShadowSample> recentShadowSamples,
                              ShadowView shadow, CanaryView canary) {
        public RoutingView(boolean localOnly, List<String> allowedPrivateHosts,
                           Map<String, List<String>> routes, List<RoutingEndpointView> endpoints) {
            this(localOnly, allowedPrivateHosts, routes, endpoints, List.of(), null, null);
        }

        public RoutingView(boolean localOnly, List<String> allowedPrivateHosts,
                           Map<String, List<String>> routes, List<RoutingEndpointView> endpoints,
                           List<ShadowSample> recentShadowSamples) {
            this(localOnly, allowedPrivateHosts, routes, endpoints, recentShadowSamples, null, null);
        }

        public RoutingView {
            allowedPrivateHosts = allowedPrivateHosts == null ? List.of() : List.copyOf(allowedPrivateHosts);
            routes = routes == null ? Map.of() : Map.copyOf(routes);
            endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
            recentShadowSamples = recentShadowSamples == null ? List.of() : List.copyOf(recentShadowSamples);
        }
    }
}
