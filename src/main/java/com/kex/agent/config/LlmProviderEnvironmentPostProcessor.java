// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.util.StringUtils;

/**
 * Traduit les valeurs conviviales de {@code KEX_AGENT_LLM_PROVIDER} ({@code openrouter},
 * {@code gemini}, {@code openai}, {@code anthropic}) vers les propriétés Spring AI attendues avant
 * l'évaluation des autoconfigurations de modèles.
 *
 * <p>OpenRouter, OpenAI et Google Gemini exposent tous l'API compatible OpenAI
 * ({@code /chat/completions} et {@code /models}) : un seul starter Spring AI suffit, sans tirer de
 * SDK supplémentaire ni multiplier les risques de conflits de {@code ChatModel}. Le réglage
 * historique {@code KEX_AGENT_LLM_PROVIDER=openai} accompagné de {@code OPENROUTER_API_KEY} reste
 * acheminé vers OpenRouter pour préserver la rétrocompatibilité.
 */
public class LlmProviderEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String PROPERTY_SOURCE_NAME = "kexLlmProviderOverrides";

    static final String OPENROUTER_DEFAULT_URL = "https://openrouter.ai/api/v1";
    static final String OPENROUTER_DEFAULT_MODEL = "openai/gpt-oss-120b:free";
    static final String OPENAI_DEFAULT_URL = "https://api.openai.com/v1";
    static final String OPENAI_DEFAULT_MODEL = "gpt-4o";
    static final String GEMINI_DEFAULT_URL = "https://generativelanguage.googleapis.com/v1beta/openai";
    static final String GEMINI_DEFAULT_MODEL = "gemini-2.5-flash";
    static final String MISTRAL_DEFAULT_URL = "https://api.mistral.ai/v1";
    static final String MISTRAL_DEFAULT_MODEL = "mistral-large-latest";

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (hasLocalProfile(environment)) {
            return;
        }
        String raw = environment.getProperty("KEX_AGENT_LLM_PROVIDER");
        if (!StringUtils.hasText(raw)) {
            raw = environment.getProperty("spring.ai.model.chat");
        }
        if (!StringUtils.hasText(raw)) {
            return;
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        Map<String, Object> overrides = switch (normalized) {
            case "openrouter" -> openAiCompatibleOverrides(
                    environment,
                    firstNonBlank(environment, "OPENROUTER_BASE_URL", OPENROUTER_DEFAULT_URL),
                    environment.getProperty("OPENROUTER_API_KEY", ""),
                    firstNonBlank(environment, "OPENROUTER_MODEL", OPENROUTER_DEFAULT_MODEL));
            case "gemini" -> openAiCompatibleOverrides(
                    environment,
                    firstNonBlank(environment, "GEMINI_BASE_URL", GEMINI_DEFAULT_URL),
                    environment.getProperty("GEMINI_API_KEY", ""),
                    firstNonBlank(environment, "GEMINI_MODEL", GEMINI_DEFAULT_MODEL));
            case "mistral" -> openAiCompatibleOverrides(
                    environment,
                    firstNonBlank(environment, "MISTRAL_BASE_URL", MISTRAL_DEFAULT_URL),
                    environment.getProperty("MISTRAL_API_KEY", ""),
                    firstNonBlank(environment, "MISTRAL_MODEL", MISTRAL_DEFAULT_MODEL));
            case "openai" -> directOpenAiSelected(environment)
                    ? openAiCompatibleOverrides(
                            environment,
                            firstNonBlank(environment, "OPENAI_BASE_URL", OPENAI_DEFAULT_URL),
                            environment.getProperty("OPENAI_API_KEY", ""),
                            firstNonBlank(environment, "OPENAI_MODEL", OPENAI_DEFAULT_MODEL))
                    : Map.of();
            default -> Map.of();
        };
        if (!overrides.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, overrides));
        }
    }

    private static Map<String, Object> openAiCompatibleOverrides(
            ConfigurableEnvironment environment, String baseUrl, String apiKey, String model) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("spring.ai.model.chat", "openai");
        if (!hasExplicitProperty(environment, "spring.ai.openai.base-url")) {
            props.put("spring.ai.openai.base-url", baseUrl);
        }
        if (!hasExplicitProperty(environment, "spring.ai.openai.api-key")) {
            props.put("spring.ai.openai.api-key", apiKey);
        }
        if (!hasExplicitProperty(environment, "spring.ai.openai.chat.options.model")) {
            props.put("spring.ai.openai.chat.options.model", model);
        }
        return props;
    }

    /**
     * Bascule {@code KEX_AGENT_LLM_PROVIDER=openai} vers l'API OpenAI directe dès qu'une variable
     * {@code OPENAI_*} est posée sans variable {@code OPENROUTER_*}, tout en conservant le
     * comportement historique OpenRouter quand {@code OPENROUTER_API_KEY} ou
     * {@code OPENROUTER_BASE_URL} est utilisé.
     */
    private static boolean directOpenAiSelected(ConfigurableEnvironment environment) {
        boolean hasOpenAiVar = StringUtils.hasText(environment.getProperty("OPENAI_API_KEY"))
                || StringUtils.hasText(environment.getProperty("OPENAI_BASE_URL"))
                || StringUtils.hasText(environment.getProperty("OPENAI_MODEL"));
        boolean hasOpenRouterVar = StringUtils.hasText(environment.getProperty("OPENROUTER_API_KEY"))
                || StringUtils.hasText(environment.getProperty("OPENROUTER_BASE_URL"));
        return hasOpenAiVar && !hasOpenRouterVar;
    }

    private static boolean hasLocalProfile(ConfigurableEnvironment environment) {
        for (String profile : environment.getActiveProfiles()) {
            if ("ollama".equalsIgnoreCase(profile) || "vllm".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        String local = environment.getProperty("kex.models.local-provider");
        return "ollama".equalsIgnoreCase(local) || "vllm".equalsIgnoreCase(local);
    }

    /**
     * Ne jamais écraser une propriété {@code spring.ai.openai.*} posée explicitement (test, ligne
     * de commande, profil dédié), mais remplacer les valeurs par défaut livrées dans
     * {@code application.yml}.
     */
    private static boolean hasExplicitProperty(ConfigurableEnvironment environment, String key) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            String name = source.getName();
            if (name.contains("application.yml") || PROPERTY_SOURCE_NAME.equals(name)) {
                continue;
            }
            if (source.containsProperty(key)) {
                return true;
            }
        }
        return false;
    }

    private static String firstNonBlank(ConfigurableEnvironment environment, String envKey, String fallback) {
        String value = environment.getProperty(envKey);
        return StringUtils.hasText(value) ? value.strip() : fallback;
    }
}
