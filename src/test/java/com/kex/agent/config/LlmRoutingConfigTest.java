// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LlmRoutingConfigTest {

    @Test
    void instantiates_routing_chat_model_from_config() {
        LlmRoutingProperties.Endpoint openaiEp = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OPENAI, null, "key1", "gpt-4o", Duration.ofSeconds(30), 4096, 0.2);
        LlmRoutingProperties.Endpoint anthropicEp = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.ANTHROPIC, null, "key2", "claude-3-5-sonnet", Duration.ofSeconds(30), 4096, 0.2);
        LlmRoutingProperties.Endpoint openrouterEp = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OPENROUTER, null, "key3", "openai/gpt-oss-120b:free", Duration.ofSeconds(30), 4096, 0.2);
        LlmRoutingProperties.Endpoint geminiEp = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.GEMINI, null, "key4", "gemini-2.5-flash", Duration.ofSeconds(30), 4096, 0.2);
        LlmRoutingProperties.Endpoint mistralEp = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.MISTRAL, null, "key5", "mistral-large-latest", Duration.ofSeconds(30), 4096, 0.2);

        assertThat(openaiEp.baseUrl()).isEqualTo("https://api.openai.com/v1");
        assertThat(openrouterEp.baseUrl()).isEqualTo("https://openrouter.ai/api/v1");
        assertThat(geminiEp.baseUrl()).isEqualTo("https://generativelanguage.googleapis.com/v1beta/openai");
        assertThat(mistralEp.baseUrl()).isEqualTo("https://api.mistral.ai/v1");

        LlmRoutingProperties properties = new LlmRoutingProperties(true, false,
                Map.of("m1", openaiEp, "m2", anthropicEp, "m3", openrouterEp, "m4", geminiEp, "m5", mistralEp),
                Map.of(LlmRoutingProperties.Task.CHAT, List.of("m1", "m2", "m3", "m4", "m5")));

        LlmRoutingConfig config = new LlmRoutingConfig();
        var registry = io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry.ofDefaults();
        RoutingChatModel router = config.routingChatModel(properties, ObservationRegistry.NOOP,
                org.mockito.Mockito.mock(com.kex.agent.agent.TokenBudgetService.class),
                provider(registry), provider(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));

        assertThat(router).isNotNull();
        assertThat(router.endpointCircuitStates()).containsKeys("m1", "m2", "m3", "m4", "m5");
    }

    private static <T> org.springframework.beans.factory.ObjectProvider<T> provider(T value) {
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<T> mock = org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.BDDMockito.given(mock.getIfAvailable()).willReturn(value);
        return mock;
    }

    /** Une route Anthropic garde le cache du modèle par défaut : sinon un modèle plus léger coûte plus. */
    @Test
    void une_route_anthropic_garde_le_cache_de_l_historique() {
        LlmRoutingProperties.Endpoint light = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.ANTHROPIC, null, "key", "claude-haiku-5-5", null, null, null);

        var cache = LlmRoutingConfig.anthropicOptions(light).getCacheOptions();

        assertThat(cache.getStrategy()).isEqualTo(org.springframework.ai.anthropic.AnthropicCacheStrategy.CONVERSATION_HISTORY);
        assertThat(cache.isMultiBlockSystemCaching()).isTrue();
    }
}
