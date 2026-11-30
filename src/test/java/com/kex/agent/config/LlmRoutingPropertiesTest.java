// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmRoutingPropertiesTest {

    @Test
    void accepte_profils_etendus_et_hotes_prives_autorises_sous_local_only() {
        assertThat(LlmRoutingProperties.Task.parseOrDefault("reasoning"))
                .isEqualTo(LlmRoutingProperties.Task.REASONING);
        assertThat(LlmRoutingProperties.Task.parseOrDefault(" sql "))
                .isEqualTo(LlmRoutingProperties.Task.SQL);
        assertThat(LlmRoutingProperties.Task.parseOrDefault("profil-inconnu"))
                .isEqualTo(LlmRoutingProperties.Task.CHAT);

        var caps = new LlmRoutingProperties.Capabilities(false, true, true, 32768);
        var looped = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.VLLM, "http://loopedqwen:8000/v1", null, "loopedqwen",
                Duration.ofSeconds(60), 2048, 0.1, caps, Map.of("enable_thinking", false));

        var props = new LlmRoutingProperties(true, true, Set.of("loopedqwen"),
                Map.of("looped", looped),
                Map.of(LlmRoutingProperties.Task.CHAT, List.of("looped"),
                        LlmRoutingProperties.Task.REASONING, List.of("looped")));

        assertThat(props.allowedPrivateHosts()).containsExactly("loopedqwen");
        assertThat(props.route(LlmRoutingProperties.Task.SQL)).containsExactly("looped");
        assertThat(looped.capabilities().toolCalling()).isFalse();
        assertThat(looped.extraBody()).containsEntry("enable_thinking", false);

        assertThatThrownBy(() -> new LlmRoutingProperties(true, true, Set.of(),
                Map.of("looped", looped), Map.of(LlmRoutingProperties.Task.CHAT, List.of("looped"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("local-only");

        assertThatThrownBy(() -> new LlmRoutingProperties.Capabilities(true, true, true, 512))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void valide_shadow_et_canary_sous_local_only() {
        var epLocal = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.VLLM, "http://localhost:8000/v1", null, "main-local", null, null, null);
        var epHosted = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OPENAI, "https://api.openai.com/v1", "k", "gpt-4o", null, null, null);

        var shadow = new LlmRoutingProperties.ShadowConfig(true, "shadow-ep", 1.0,
                Set.of(LlmRoutingProperties.Task.REASONING));
        var canary = new LlmRoutingProperties.CanaryConfig("canary-ep", 0.5, Set.of("ops"),
                Set.of(LlmRoutingProperties.Task.DIAGNOSTIC));

        var props = new LlmRoutingProperties(true, true, Set.of(),
                Map.of("main", epLocal, "shadow-ep", epLocal, "canary-ep", epLocal),
                Map.of(LlmRoutingProperties.Task.CHAT, List.of("main")),
                shadow, canary);
        assertThat(props.shadow().enabled()).isTrue();
        assertThat(props.canary().active()).isTrue();

        // Hébergé interdit en shadow ou canary sous localOnly=true.
        assertThatThrownBy(() -> new LlmRoutingProperties(true, true, Set.of(),
                Map.of("main", epLocal, "hosted", epHosted),
                Map.of(LlmRoutingProperties.Task.CHAT, List.of("main")),
                new LlmRoutingProperties.ShadowConfig(true, "hosted", 0.5, Set.of()),
                LlmRoutingProperties.CanaryConfig.DISABLED))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("local-only");

        assertThatThrownBy(() -> new LlmRoutingProperties.ShadowConfig(true, "m", 1.5, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new LlmRoutingProperties.CanaryConfig("m", -0.1, Set.of(), Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void applies_default_base_urls_and_validates_endpoints() {
        LlmRoutingProperties.Endpoint ollama = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OLLAMA, null, null, "llama3", null, null, null);
        assertThat(ollama.baseUrl()).isEqualTo("http://localhost:11434/v1");
        assertThat(ollama.apiKey()).isEqualTo("kex-local");

        LlmRoutingProperties.Endpoint vllm = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.VLLM, null, null, "vllm-model", null, null, null);
        assertThat(vllm.baseUrl()).isEqualTo("http://localhost:8000/v1");

        LlmRoutingProperties.Endpoint openai = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OPENAI, null, "key1", "gpt-4o", null, null, null);
        assertThat(openai.baseUrl()).isEqualTo("https://api.openai.com/v1");

        LlmRoutingProperties.Endpoint anthropic = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.ANTHROPIC, null, "key2", "claude-3-5-sonnet", null, null, null);
        assertThat(anthropic.baseUrl()).isEqualTo("https://api.anthropic.com");

        assertThat(ollama.toString()).contains("REDACTED");

        // Invalid parameters
        assertThatThrownBy(() -> new LlmRoutingProperties.Endpoint(null, null, "key", "model", null, null, null))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new LlmRoutingProperties.Endpoint(LlmRoutingProperties.Provider.OPENAI, "https://api.openai.com", null, "model", null, null, null))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new LlmRoutingProperties.Endpoint(LlmRoutingProperties.Provider.OPENAI, "https://api.openai.com", "key", "model", Duration.ofSeconds(-1), null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
