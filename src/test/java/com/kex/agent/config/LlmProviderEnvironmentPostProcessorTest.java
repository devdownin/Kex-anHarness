// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class LlmProviderEnvironmentPostProcessorTest {

    private final LlmProviderEnvironmentPostProcessor processor = new LlmProviderEnvironmentPostProcessor();

    @Test
    void traduit_gemini_vers_le_point_d_acces_compatible_openai_de_google() {
        MockEnvironment env = new MockEnvironment();
        env.getPropertySources().addLast(new MapPropertySource("Config resource 'classpath:/application.yml'", Map.of(
                "spring.ai.model.chat", "gemini",
                "spring.ai.openai.base-url", "https://openrouter.ai/api/v1",
                "spring.ai.openai.api-key", "",
                "spring.ai.openai.chat.options.model", "openai/gpt-oss-120b:free")));
        env.setProperty("KEX_AGENT_LLM_PROVIDER", "gemini");
        env.setProperty("GEMINI_API_KEY", "AIza-test");
        env.setProperty("GEMINI_MODEL", "gemini-2.5-pro");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getProperty("spring.ai.model.chat")).isEqualTo("openai");
        assertThat(env.getProperty("spring.ai.openai.base-url"))
                .isEqualTo("https://generativelanguage.googleapis.com/v1beta/openai");
        assertThat(env.getProperty("spring.ai.openai.api-key")).isEqualTo("AIza-test");
        assertThat(env.getProperty("spring.ai.openai.chat.options.model")).isEqualTo("gemini-2.5-pro");
        assertThat(processor.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE);
    }

    @Test
    void traduit_mistral_vers_l_api_officielle_mistral() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("KEX_AGENT_LLM_PROVIDER", "mistral");
        env.setProperty("MISTRAL_API_KEY", "mistral-key-test");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getProperty("spring.ai.model.chat")).isEqualTo("openai");
        assertThat(env.getProperty("spring.ai.openai.base-url")).isEqualTo("https://api.mistral.ai/v1");
        assertThat(env.getProperty("spring.ai.openai.api-key")).isEqualTo("mistral-key-test");
        assertThat(env.getProperty("spring.ai.openai.chat.options.model")).isEqualTo("mistral-large-latest");
    }

    @Test
    void traduit_openrouter_avec_ses_defauts() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("KEX_AGENT_LLM_PROVIDER", "openrouter");
        env.setProperty("OPENROUTER_API_KEY", "sk-or-test");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getProperty("spring.ai.model.chat")).isEqualTo("openai");
        assertThat(env.getProperty("spring.ai.openai.base-url")).isEqualTo("https://openrouter.ai/api/v1");
        assertThat(env.getProperty("spring.ai.openai.api-key")).isEqualTo("sk-or-test");
        assertThat(env.getProperty("spring.ai.openai.chat.options.model")).isEqualTo("openai/gpt-oss-120b:free");
    }

    @Test
    void bascule_openai_vers_l_api_directe_quand_openai_api_key_est_definie() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("KEX_AGENT_LLM_PROVIDER", "openai");
        env.setProperty("OPENAI_API_KEY", "sk-openai-test");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getProperty("spring.ai.model.chat")).isEqualTo("openai");
        assertThat(env.getProperty("spring.ai.openai.base-url")).isEqualTo("https://api.openai.com/v1");
        assertThat(env.getProperty("spring.ai.openai.api-key")).isEqualTo("sk-openai-test");
        assertThat(env.getProperty("spring.ai.openai.chat.options.model")).isEqualTo("gpt-4o");
    }

    @Test
    void conserve_openrouter_pour_openai_quand_openrouter_api_key_est_definie() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("KEX_AGENT_LLM_PROVIDER", "openai");
        env.setProperty("OPENROUTER_API_KEY", "sk-or-legacy");

        processor.postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getPropertySources().contains(LlmProviderEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
    }

    @Test
    void respecte_un_profil_local_et_les_proprietes_explicites() {
        MockEnvironment localEnv = new MockEnvironment();
        localEnv.setActiveProfiles("ollama");
        localEnv.setProperty("KEX_AGENT_LLM_PROVIDER", "gemini");
        processor.postProcessEnvironment(localEnv, new SpringApplication());
        assertThat(localEnv.getPropertySources().contains(LlmProviderEnvironmentPostProcessor.PROPERTY_SOURCE_NAME))
                .isFalse();

        MockEnvironment explicitEnv = new MockEnvironment();
        explicitEnv.setProperty("spring.ai.model.chat", "gemini");
        explicitEnv.setProperty("spring.ai.openai.base-url", "https://proxy.corp/gemini");
        explicitEnv.setProperty("spring.ai.openai.api-key", "explicit-key");
        explicitEnv.setProperty("spring.ai.openai.chat.options.model", "gemini-2.5-flash-lite");

        processor.postProcessEnvironment(explicitEnv, new SpringApplication());

        assertThat(explicitEnv.getProperty("spring.ai.model.chat")).isEqualTo("openai");
        assertThat(explicitEnv.getProperty("spring.ai.openai.base-url")).isEqualTo("https://proxy.corp/gemini");
        assertThat(explicitEnv.getProperty("spring.ai.openai.api-key")).isEqualTo("explicit-key");
        assertThat(explicitEnv.getProperty("spring.ai.openai.chat.options.model")).isEqualTo("gemini-2.5-flash-lite");
    }

    @Test
    void reste_inerte_sans_fournisseur_ou_sur_anthropic() {
        MockEnvironment empty = new MockEnvironment();
        processor.postProcessEnvironment(empty, new SpringApplication());
        assertThat(empty.getPropertySources().contains(LlmProviderEnvironmentPostProcessor.PROPERTY_SOURCE_NAME))
                .isFalse();

        MockEnvironment anthropic = new MockEnvironment();
        anthropic.setProperty("KEX_AGENT_LLM_PROVIDER", "anthropic");
        processor.postProcessEnvironment(anthropic, new SpringApplication());
        assertThat(anthropic.getPropertySources().contains(LlmProviderEnvironmentPostProcessor.PROPERTY_SOURCE_NAME))
                .isFalse();
    }
}
