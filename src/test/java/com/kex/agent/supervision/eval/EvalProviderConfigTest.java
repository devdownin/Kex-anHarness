// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvalProviderConfigTest {

    @Test
    void resout_anthropic_et_openai_avec_valeurs_par_defaut() {
        EvalProviderConfig anthropic = EvalProviderConfig.fromEnv(Map.of(
                "KEX_EVAL_MODEL", "claude-sonnet-4",
                "ANTHROPIC_API_KEY", "sk-ant-test")::get);
        assertThat(anthropic.provider()).isEqualTo("anthropic");
        assertThat(anthropic.springChatModel()).isEqualTo("anthropic");
        assertThat(anthropic.timeout()).isEqualTo("90s");
        assertThat(anthropic.disableRetries()).isFalse();

        EvalProviderConfig openai = EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "openai",
                "KEX_EVAL_MODEL", "qwen/qwen3-8b",
                "OPENROUTER_API_KEY", "sk-or-test")::get);
        assertThat(openai.provider()).isEqualTo("openai");
        assertThat(openai.springChatModel()).isEqualTo("openai");
        assertThat(openai.apiKey()).isEqualTo("sk-or-test");
        assertThat(openai.baseUrl()).isNull();
    }

    @Test
    void resout_openrouter_openai_direct_gemini_et_mistral() {
        EvalProviderConfig openrouter = EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "openrouter",
                "KEX_EVAL_MODEL", "openai/gpt-4o-mini",
                "OPENROUTER_API_KEY", "sk-or-test")::get);
        assertThat(openrouter.springChatModel()).isEqualTo("openai");
        assertThat(openrouter.apiKey()).isEqualTo("sk-or-test");
        assertThat(openrouter.baseUrl()).isEqualTo("https://openrouter.ai/api/v1");

        EvalProviderConfig openaiDirect = EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "openai",
                "KEX_EVAL_MODEL", "gpt-4o",
                "OPENAI_API_KEY", "sk-openai-test")::get);
        assertThat(openaiDirect.springChatModel()).isEqualTo("openai");
        assertThat(openaiDirect.apiKey()).isEqualTo("sk-openai-test");
        assertThat(openaiDirect.baseUrl()).isEqualTo("https://api.openai.com/v1");

        EvalProviderConfig gemini = EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "gemini",
                "KEX_EVAL_MODEL", "gemini-2.5-flash",
                "GEMINI_API_KEY", "AIza-test")::get);
        assertThat(gemini.springChatModel()).isEqualTo("openai");
        assertThat(gemini.apiKey()).isEqualTo("AIza-test");
        assertThat(gemini.baseUrl()).isEqualTo("https://generativelanguage.googleapis.com/v1beta/openai");

        EvalProviderConfig mistral = EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "mistral",
                "KEX_EVAL_MODEL", "mistral-large-latest",
                "MISTRAL_API_KEY", "mistral-test")::get);
        assertThat(mistral.springChatModel()).isEqualTo("openai");
        assertThat(mistral.apiKey()).isEqualTo("mistral-test");
        assertThat(mistral.baseUrl()).isEqualTo("https://api.mistral.ai/v1");
    }

    @Test
    void resout_local_avec_cle_par_defaut_timeout_long_retries_coupes_et_extra_body() {
        EvalProviderConfig local = EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "local",
                "KEX_EVAL_MODEL", "loopedqwen-reasoning",
                "KEX_EVAL_BASE_URL", "http://127.0.0.1:8000/v1",
                "KEX_EVAL_EXTRA_BODY", "{\"num_loops\":4,\"use_cache\":true}")::get);

        assertThat(local.provider()).isEqualTo("local");
        assertThat(local.springChatModel()).isEqualTo("openai");
        assertThat(local.apiKey()).isEqualTo("kex-local");
        assertThat(local.baseUrl()).isEqualTo("http://127.0.0.1:8000/v1");
        assertThat(local.timeout()).isEqualTo("300s");
        assertThat(local.disableRetries()).isTrue();
        assertThat(local.extraBody()).containsEntry("num_loops", 4).containsEntry("use_cache", true);

        Map<String, Object> bound = new LinkedHashMap<>();
        local.applyTo(new DynamicPropertyRegistry() {
            @Override
            public void add(String name, Supplier<Object> valueSupplier) {
                bound.put(name, valueSupplier.get());
            }
        });
        assertThat(bound)
                .containsEntry("spring.ai.model.chat", "openai")
                .containsEntry("spring.ai.openai.base-url", "http://127.0.0.1:8000/v1")
                .containsEntry("spring.ai.openai.max-retries", 0)
                .containsEntry("spring.ai.openai.timeout", "300s")
                .containsEntry("kex.agent.request-timeout", "300s")
                .containsEntry("spring.ai.openai.chat.options.extra-body.num_loops", 4)
                .containsEntry("spring.ai.openai.chat.options.extra-body.use_cache", true);
    }

    @Test
    void rejette_provider_url_timeout_ou_extra_body_invalides() {
        assertThatThrownBy(() -> EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "bedrock",
                "KEX_EVAL_MODEL", "m")::get))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "local",
                "KEX_EVAL_MODEL", "m",
                "KEX_EVAL_BASE_URL", "ftp://localhost:8000")::get))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "local",
                "KEX_EVAL_MODEL", "m",
                "KEX_EVAL_BASE_URL", "http://localhost:8000/v1",
                "KEX_EVAL_TIMEOUT", "jamais")::get))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> EvalProviderConfig.fromEnv(Map.of(
                "KEX_AGENT_LLM_PROVIDER", "local",
                "KEX_EVAL_MODEL", "m",
                "KEX_EVAL_BASE_URL", "http://localhost:8000/v1",
                "KEX_EVAL_EXTRA_BODY", "[1,2,3]")::get))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
