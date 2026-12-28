// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.net.URI;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * Résout les paramètres fournisseur/modèle d'une campagne d'évaluation (`anthropic`, `openai` ou
 * `local` compatible OpenAI), y compris le délai maximal et les champs JSON `extra-body` destinés
 * aux runtimes expérimentaux (ex. LoopedQwen).
 */
public record EvalProviderConfig(
        String provider,
        String springChatModel,
        String apiKey,
        String baseUrl,
        String model,
        String timeout,
        boolean disableRetries,
        Map<String, Object> extraBody) {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern DURATION_PATTERN = Pattern.compile("^\\d+(ms|s|m|h)$");

    public EvalProviderConfig {
        extraBody = extraBody == null ? Map.of() : Map.copyOf(extraBody);
    }

    public static EvalProviderConfig fromEnv(Function<String, String> env) {
        String rawProvider = env.apply("KEX_AGENT_LLM_PROVIDER");
        String provider = (rawProvider == null || rawProvider.isBlank())
                ? "anthropic"
                : rawProvider.strip().toLowerCase(Locale.ROOT);
        String model = required(env, "KEX_EVAL_MODEL");

        String springChatModel;
        String apiKey;
        String baseUrl = null;
        boolean disableRetries;
        String defaultTimeout;

        switch (provider) {
            case "anthropic" -> {
                springChatModel = "anthropic";
                apiKey = required(env, "ANTHROPIC_API_KEY");
                disableRetries = false;
                defaultTimeout = "90s";
            }
            case "openrouter" -> {
                springChatModel = "openai";
                String explicitKey = env.apply("KEX_EVAL_API_KEY");
                apiKey = (explicitKey != null && !explicitKey.isBlank())
                        ? explicitKey.strip()
                        : required(env, "OPENROUTER_API_KEY");
                String rawUrl = env.apply("KEX_EVAL_BASE_URL");
                baseUrl = (rawUrl != null && !rawUrl.isBlank())
                        ? validatedHttpUrl(rawUrl)
                        : "https://openrouter.ai/api/v1";
                disableRetries = false;
                defaultTimeout = "90s";
            }
            case "gemini" -> {
                springChatModel = "openai";
                String explicitKey = env.apply("KEX_EVAL_API_KEY");
                apiKey = (explicitKey != null && !explicitKey.isBlank())
                        ? explicitKey.strip()
                        : required(env, "GEMINI_API_KEY");
                String rawUrl = env.apply("KEX_EVAL_BASE_URL");
                baseUrl = (rawUrl != null && !rawUrl.isBlank())
                        ? validatedHttpUrl(rawUrl)
                        : "https://generativelanguage.googleapis.com/v1beta/openai";
                disableRetries = false;
                defaultTimeout = "90s";
            }
            case "mistral" -> {
                springChatModel = "openai";
                String explicitKey = env.apply("KEX_EVAL_API_KEY");
                apiKey = (explicitKey != null && !explicitKey.isBlank())
                        ? explicitKey.strip()
                        : required(env, "MISTRAL_API_KEY");
                String rawUrl = env.apply("KEX_EVAL_BASE_URL");
                baseUrl = (rawUrl != null && !rawUrl.isBlank())
                        ? validatedHttpUrl(rawUrl)
                        : "https://api.mistral.ai/v1";
                disableRetries = false;
                defaultTimeout = "90s";
            }
            case "openai" -> {
                springChatModel = "openai";
                String explicitKey = env.apply("KEX_EVAL_API_KEY");
                String openAiKey = env.apply("OPENAI_API_KEY");
                if (explicitKey != null && !explicitKey.isBlank()) {
                    apiKey = explicitKey.strip();
                } else if (openAiKey != null && !openAiKey.isBlank()) {
                    apiKey = openAiKey.strip();
                    baseUrl = "https://api.openai.com/v1";
                } else {
                    apiKey = required(env, "OPENROUTER_API_KEY");
                }
                String rawUrl = env.apply("KEX_EVAL_BASE_URL");
                if (rawUrl != null && !rawUrl.isBlank()) {
                    baseUrl = validatedHttpUrl(rawUrl);
                }
                disableRetries = false;
                defaultTimeout = "90s";
            }
            case "local" -> {
                springChatModel = "openai";
                baseUrl = validatedHttpUrl(required(env, "KEX_EVAL_BASE_URL"));
                String explicitKey = env.apply("KEX_EVAL_API_KEY");
                apiKey = (explicitKey == null || explicitKey.isBlank()) ? "kex-local" : explicitKey.strip();
                disableRetries = true;
                defaultTimeout = "300s";
            }
            default -> throw new IllegalStateException(
                    "Evaluation provider must be anthropic, openrouter, openai, gemini, mistral or local");
        }

        String rawTimeout = env.apply("KEX_EVAL_TIMEOUT");
        String timeout = (rawTimeout == null || rawTimeout.isBlank())
                ? defaultTimeout
                : validatedTimeout(rawTimeout);
        Map<String, Object> extraBody = parseExtraBody(env.apply("KEX_EVAL_EXTRA_BODY"));

        return new EvalProviderConfig(provider, springChatModel, apiKey, baseUrl, model, timeout,
                disableRetries, extraBody);
    }

    public void applyTo(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.model.chat", () -> springChatModel);
        registry.add("spring.ai." + springChatModel + ".api-key", () -> apiKey);
        registry.add("spring.ai." + springChatModel + ".chat.options.model", () -> model);
        registry.add("kex.agent.request-timeout", () -> timeout);
        if ("openai".equals(springChatModel)) {
            registry.add("spring.ai.openai.timeout", () -> timeout);
            if (baseUrl != null) {
                registry.add("spring.ai.openai.base-url", () -> baseUrl);
            }
            if (disableRetries) {
                registry.add("spring.ai.openai.max-retries", () -> 0);
            }
            extraBody.forEach((key, value) ->
                    registry.add("spring.ai.openai.chat.options.extra-body." + key, () -> value));
        }
    }

    private static String required(Function<String, String> env, String name) {
        String value = env.apply(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Required environment: " + name);
        }
        return value.strip();
    }

    private static String validatedHttpUrl(String raw) {
        String trimmed = raw.strip();
        URI uri;
        try {
            uri = URI.create(trimmed);
        }
        catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid KEX_EVAL_BASE_URL: " + raw, ex);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!("http".equals(scheme) || "https".equals(scheme)) || uri.getHost() == null) {
            throw new IllegalArgumentException("KEX_EVAL_BASE_URL must be an HTTP(S) URL with host: " + raw);
        }
        return trimmed;
    }

    private static String validatedTimeout(String raw) {
        String trimmed = raw.strip();
        if (DURATION_PATTERN.matcher(trimmed).matches()) {
            return trimmed;
        }
        try {
            Duration parsed = Duration.parse(trimmed);
            if (parsed.isZero() || parsed.isNegative()) {
                throw new IllegalArgumentException("KEX_EVAL_TIMEOUT must be positive: " + raw);
            }
            return trimmed;
        }
        catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Invalid KEX_EVAL_TIMEOUT format: " + raw, ex);
        }
    }

    private static Map<String, Object> parseExtraBody(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            JsonNode tree = JSON.readTree(raw);
            if (tree == null || !tree.isObject()) {
                throw new IllegalArgumentException("KEX_EVAL_EXTRA_BODY must be a JSON object");
            }
            Map<String, Object> parsed = JSON.convertValue(tree, new TypeReference<LinkedHashMap<String, Object>>() { });
            return Map.copyOf(parsed);
        }
        catch (IllegalArgumentException ex) {
            throw ex;
        }
        catch (Exception ex) {
            throw new IllegalArgumentException("Invalid JSON in KEX_EVAL_EXTRA_BODY", ex);
        }
    }
}
