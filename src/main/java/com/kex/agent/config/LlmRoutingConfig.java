// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.LinkedHashMap;
import java.util.Map;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.models", name = "enabled", havingValue = "true")
class LlmRoutingConfig {

    @Bean
    @Primary
    RoutingChatModel routingChatModel(LlmRoutingProperties properties,
            ObservationRegistry observations,
            com.kex.agent.agent.TokenBudgetService budgets,
            ObjectProvider<CircuitBreakerRegistry> circuitBreakers,
            ObjectProvider<MeterRegistry> meters) {
        return createRoutingChatModel(properties, observations, budgets,
                circuitBreakers == null ? null : circuitBreakers.getIfAvailable(),
                meters == null ? null : meters.getIfAvailable());
    }

    RoutingChatModel routingChatModel(LlmRoutingProperties properties,
            ObservationRegistry observations,
            com.kex.agent.agent.TokenBudgetService budgets) {
        return createRoutingChatModel(properties, observations, budgets, null, null);
    }

    private RoutingChatModel createRoutingChatModel(LlmRoutingProperties properties,
            ObservationRegistry observations,
            com.kex.agent.agent.TokenBudgetService budgets,
            CircuitBreakerRegistry circuitBreakerRegistry,
            MeterRegistry meters) {
        Map<String, ChatModel> models = new LinkedHashMap<>();
        properties.endpoints().forEach((name, endpoint) -> {
            // Disable SDK retries: each explicitly configured destination gets one bounded
            // attempt.
            ChatModel model = endpoint.provider() == LlmRoutingProperties.Provider.ANTHROPIC
                    ? AnthropicChatModel.builder().options(anthropicOptions(endpoint))
                            .observationRegistry(observations).build()
                    : OpenAiChatModel.builder().options(openAiOptions(endpoint))
                            .observationRegistry(observations).build();
            models.put(name, new BudgetedChatModel(model, () -> budgets));
        });
        return new RoutingChatModel(properties, models, circuitBreakerRegistry, meters);
    }

    static OpenAiChatOptions openAiOptions(LlmRoutingProperties.Endpoint endpoint) {
        var builder = OpenAiChatOptions.builder()
                .baseUrl(endpoint.baseUrl()).apiKey(endpoint.apiKey()).model(endpoint.model())
                .timeout(endpoint.timeout()).maxRetries(0).maxTokens(endpoint.maxTokens())
                .temperature(endpoint.temperature());
        if (!endpoint.extraBody().isEmpty()) {
            builder.extraBody(endpoint.extraBody());
        }
        return builder.build();
    }

    /**
     * Même cache que le modèle par défaut
     * (spring.ai.anthropic.chat.options.cache-options) : sans
     * lui, router les cycles vers un modèle plus léger aurait fait payer tout
     * l'historique de la
     * boucle d'outils au plein tarif — et perdu plus qu'il ne gagnait.
     */
    static AnthropicChatOptions anthropicOptions(LlmRoutingProperties.Endpoint endpoint) {
        return AnthropicChatOptions.builder()
                .baseUrl(endpoint.baseUrl()).apiKey(endpoint.apiKey()).model(endpoint.model())
                .timeout(endpoint.timeout()).maxRetries(0).maxTokens(endpoint.maxTokens())
                .temperature(endpoint.temperature())
                .cacheOptions(org.springframework.ai.anthropic.AnthropicCacheOptions.builder()
                        .strategy(org.springframework.ai.anthropic.AnthropicCacheStrategy.CONVERSATION_HISTORY)
                        .multiBlockSystemCaching(true).build())
                .build();
    }
}
