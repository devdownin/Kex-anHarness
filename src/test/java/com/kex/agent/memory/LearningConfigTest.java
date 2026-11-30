// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.kex.agent.config.LlmRoutingProperties;
import com.kex.agent.config.LlmRoutingProperties.CanaryConfig;
import com.kex.agent.config.LlmRoutingProperties.Capabilities;
import com.kex.agent.config.LlmRoutingProperties.Endpoint;
import com.kex.agent.config.LlmRoutingProperties.Provider;
import com.kex.agent.config.LlmRoutingProperties.ShadowConfig;
import com.kex.agent.config.LlmRoutingProperties.Task;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LearningConfigTest {

    @Test
    void repli_sur_la_configuration_historique_quand_le_routage_est_absent_ou_desactive() {
        assertThat(LearningConfig.resolveActiveModel(null, "claude-sonnet-4")).isEqualTo("claude-sonnet-4");
        assertThat(LearningConfig.resolveActiveProvider(null, "anthropic")).isEqualTo("anthropic");

        var disabled = routing(false,
                Map.of("main", new Endpoint(Provider.OPENAI, "http://localhost:8000/v1", "k", "qwen",
                        Duration.ofSeconds(30), 2048, 0.2, Capabilities.FULL, Map.of())),
                Map.of(Task.CHAT, List.of("main")));

        assertThat(LearningConfig.resolveActiveModel(disabled, "claude-sonnet-4")).isEqualTo("claude-sonnet-4");
        assertThat(LearningConfig.resolveActiveProvider(disabled, "anthropic")).isEqualTo("anthropic");
    }

    @Test
    void resout_le_modele_et_le_fournisseur_actifs_depuis_la_route_chat() {
        var chatEp = new Endpoint(Provider.OPENAI, "http://localhost:8000/v1", "k", "gemma-4-e4b-it",
                Duration.ofSeconds(30), 2048, 0.2, Capabilities.FULL, Map.of());
        var anthropicEp = new Endpoint(Provider.ANTHROPIC, null, "k", "claude-haiku-4-5",
                Duration.ofSeconds(30), 2048, 0.2, Capabilities.FULL, Map.of());

        var openAiChat = routing(true, Map.of("chatEp", chatEp, "anthropicEp", anthropicEp),
                Map.of(Task.CHAT, List.of("chatEp"), Task.DIAGNOSTIC, List.of("anthropicEp")));
        assertThat(LearningConfig.resolveActiveModel(openAiChat, "fallback")).isEqualTo("gemma-4-e4b-it");
        assertThat(LearningConfig.resolveActiveProvider(openAiChat, "anthropic")).isEqualTo("openai");

        var anthropicChat = routing(true, Map.of("anthropicEp", anthropicEp),
                Map.of(Task.CHAT, List.of("anthropicEp")));
        assertThat(LearningConfig.resolveActiveModel(anthropicChat, "fallback")).isEqualTo("claude-haiku-4-5");
        assertThat(LearningConfig.resolveActiveProvider(anthropicChat, "openai")).isEqualTo("anthropic");
    }

    private static LlmRoutingProperties routing(boolean enabled, Map<String, Endpoint> endpoints,
                                                Map<Task, List<String>> routes) {
        return new LlmRoutingProperties(enabled, false, Set.of(), endpoints, routes,
                ShadowConfig.DISABLED, CanaryConfig.DISABLED);
    }
}
