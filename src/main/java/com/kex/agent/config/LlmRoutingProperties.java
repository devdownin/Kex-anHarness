// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Operator-owned routes: a prompt can select a task, never supply an endpoint or credential. */
@ConfigurationProperties("kex.models")
public record LlmRoutingProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("false") boolean localOnly,
        @DefaultValue Set<String> allowedPrivateHosts,
        @DefaultValue Map<String, Endpoint> endpoints,
        @DefaultValue Map<Task, List<String>> routes,
        @DefaultValue ShadowConfig shadow,
        @DefaultValue CanaryConfig canary) {

    public enum Task {
        CHAT, TRIAGE, DIAGNOSTIC, REASONING, CODING, SQL, EXTRACTION, SUMMARIZATION;

        public static Task parseOrDefault(String raw) {
            if (raw == null || raw.isBlank()) {
                return CHAT;
            }
            String normalized = raw.strip().toUpperCase(Locale.ROOT);
            for (Task value : values()) {
                if (value.name().equals(normalized)) {
                    return value;
                }
            }
            return CHAT;
        }
    }

    public enum Provider { OPENAI, ANTHROPIC, OPENROUTER, GEMINI, MISTRAL, OLLAMA, VLLM }

    /**
     * Palier de capacité d'un modèle pour calibrer le contexte injecté (inspiré de Locira
     * {@code CapabilityTier} / {@code --small-model}) :
     * <ul>
     *   <li>{@code SMALL_LOCAL} : budgets compacts, règles positives impératives sans exemples négatifs verbeux ;</li>
     *   <li>{@code MID} : réglages équilibrés par défaut ;</li>
     *   <li>{@code FRONTIER} : ancres minimales sans sur-échafaudage défensif.</li>
     * </ul>
     */
    public enum CapabilityTier {
        SMALL_LOCAL(2, 3, 1500, false),
        MID(5, 5, 3000, true),
        FRONTIER(5, 5, 3000, true);

        private final int maxSummaries;
        private final int maxDomainSkills;
        private final int charactersPerSkill;
        private final boolean includeNegativeWarnings;

        CapabilityTier(int maxSummaries, int maxDomainSkills, int charactersPerSkill, boolean includeNegativeWarnings) {
            this.maxSummaries = maxSummaries;
            this.maxDomainSkills = maxDomainSkills;
            this.charactersPerSkill = charactersPerSkill;
            this.includeNegativeWarnings = includeNegativeWarnings;
        }

        public int maxSummaries() { return maxSummaries; }
        public int maxDomainSkills() { return maxDomainSkills; }
        public int charactersPerSkill() { return charactersPerSkill; }
        public boolean includeNegativeWarnings() { return includeNegativeWarnings; }
    }

    public record Capabilities(
            @DefaultValue("true") boolean toolCalling,
            @DefaultValue("true") boolean structuredOutput,
            @DefaultValue("true") boolean streaming,
            Integer maxContextTokens,
            @DefaultValue("MID") CapabilityTier tier) {

        public static final Capabilities FULL = new Capabilities(true, true, true, null, CapabilityTier.MID);

        @ConstructorBinding
        public Capabilities {
            if (maxContextTokens != null && maxContextTokens < 1024) {
                throw new IllegalArgumentException("maxContextTokens doit être >= 1024");
            }
            tier = tier == null ? CapabilityTier.MID : tier;
        }

        public Capabilities(boolean toolCalling, boolean structuredOutput, boolean streaming, Integer maxContextTokens) {
            this(toolCalling, structuredOutput, streaming, maxContextTokens, CapabilityTier.MID);
        }
    }

    public record ShadowConfig(
            @DefaultValue("false") boolean enabled,
            String endpoint,
            @DefaultValue("0.05") double sampleRate,
            @DefaultValue Set<Task> tasks) {

        public static final ShadowConfig DISABLED = new ShadowConfig(false, null, 0.05, Set.of());

        @ConstructorBinding
        public ShadowConfig {
            if (!Double.isFinite(sampleRate) || sampleRate < 0.0 || sampleRate > 1.0) {
                throw new IllegalArgumentException("shadow.sampleRate doit être compris entre 0 et 1");
            }
            tasks = tasks == null ? Set.of() : Set.copyOf(tasks);
        }
    }

    public record CanaryConfig(
            String endpoint,
            @DefaultValue("0.0") double ratio,
            @DefaultValue Set<String> tenants,
            @DefaultValue Set<Task> tasks) {

        public static final CanaryConfig DISABLED = new CanaryConfig(null, 0.0, Set.of(), Set.of());

        @ConstructorBinding
        public CanaryConfig {
            if (!Double.isFinite(ratio) || ratio < 0.0 || ratio > 1.0) {
                throw new IllegalArgumentException("canary.ratio doit être compris entre 0 et 1");
            }
            tenants = tenants == null ? Set.of()
                    : tenants.stream()
                            .filter(t -> t != null && !t.isBlank())
                            .map(String::strip)
                            .collect(Collectors.toUnmodifiableSet());
            tasks = tasks == null ? Set.of() : Set.copyOf(tasks);
        }

        public boolean active() {
            return endpoint != null && !endpoint.isBlank() && ratio > 0.0;
        }
    }

    @ConstructorBinding
    public LlmRoutingProperties {
        allowedPrivateHosts = allowedPrivateHosts == null ? Set.of()
                : allowedPrivateHosts.stream()
                        .filter(h -> h != null && !h.isBlank())
                        .map(h -> h.strip().toLowerCase(Locale.ROOT))
                        .collect(Collectors.toUnmodifiableSet());
        endpoints = endpoints == null ? Map.of() : Map.copyOf(endpoints);
        Map<String, Endpoint> configuredEndpoints = endpoints;
        Set<String> allowedHosts = allowedPrivateHosts;
        routes = routes == null ? Map.of() : routes.entrySet().stream().collect(
                Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        entry -> List.copyOf(entry.getValue())));
        shadow = shadow == null ? ShadowConfig.DISABLED : shadow;
        canary = canary == null ? CanaryConfig.DISABLED : canary;
        if (enabled) {
            if (routes.getOrDefault(Task.CHAT, List.of()).isEmpty()) {
                throw new IllegalArgumentException("kex.models.routes.chat must contain an endpoint");
            }
            routes.forEach((task, names) -> {
                if (names.isEmpty() || names.stream().distinct().count() != names.size()) {
                    throw new IllegalArgumentException("Model routes must be non-empty and contain no duplicates");
                }
                names.forEach(name -> validateDestination(name, configuredEndpoints, localOnly, allowedHosts));
            });
            if (shadow.enabled()) {
                if (shadow.endpoint() == null || shadow.endpoint().isBlank()) {
                    throw new IllegalArgumentException("shadow.endpoint requis lorsque shadow.enabled=true");
                }
                validateDestination(shadow.endpoint(), configuredEndpoints, localOnly, allowedHosts);
            }
            if (canary.active()) {
                validateDestination(canary.endpoint(), configuredEndpoints, localOnly, allowedHosts);
            }
        }
    }

    private static void validateDestination(String name, Map<String, Endpoint> endpoints,
                                            boolean localOnly, Set<String> allowedHosts) {
        Endpoint endpoint = endpoints.get(name);
        if (endpoint == null) throw new IllegalArgumentException("Unknown model endpoint: " + name);
        if (localOnly && endpoint.provider() != Provider.OLLAMA && endpoint.provider() != Provider.VLLM) {
            throw new IllegalArgumentException("local-only forbids hosted model routes");
        }
        String host = URI.create(endpoint.baseUrl()).getHost();
        String lowerHost = host == null ? "" : host.toLowerCase(Locale.ROOT);
        boolean loopback = List.of("localhost", "127.0.0.1", "[::1]", "::1").contains(lowerHost);
        if (localOnly && !loopback && !allowedHosts.contains(lowerHost)) {
            throw new IllegalArgumentException("local-only requires a loopback or allowed private model endpoint");
        }
    }

    public LlmRoutingProperties(boolean enabled, boolean localOnly,
                                Map<String, Endpoint> endpoints, Map<Task, List<String>> routes) {
        this(enabled, localOnly, Set.of(), endpoints, routes, ShadowConfig.DISABLED, CanaryConfig.DISABLED);
    }

    public LlmRoutingProperties(boolean enabled, boolean localOnly, Set<String> allowedPrivateHosts,
                                Map<String, Endpoint> endpoints, Map<Task, List<String>> routes) {
        this(enabled, localOnly, allowedPrivateHosts, endpoints, routes, ShadowConfig.DISABLED, CanaryConfig.DISABLED);
    }

    public List<String> route(Task task) {
        return routes.getOrDefault(task, routes.get(Task.CHAT));
    }

    /** Palier de capacité de la destination principale pour {@code task}, ou {@code MID} par défaut. */
    public CapabilityTier primaryTier(Task task) {
        if (!enabled) return CapabilityTier.MID;
        List<String> route = route(task == null ? Task.CHAT : task);
        if (route == null || route.isEmpty()) return CapabilityTier.MID;
        Endpoint primary = endpoints.get(route.getFirst());
        return primary == null || primary.capabilities() == null
                ? CapabilityTier.MID
                : primary.capabilities().tier();
    }

    /**
     * Les routes dont la bascule ne peut pas aller au bout : chaque destination a son propre délai,
     * et leur somme dépasse le plafond de l'échange entier. La dernière destination est alors coupée
     * par {@code kex.agent.request-timeout} avant d'avoir pu répondre — un secours qui n'en est pas un.
     */
    public List<String> routesBeyond(java.time.Duration exchange) {
        List<String> slow = new java.util.ArrayList<>();
        routes.forEach((task, names) -> {
            java.time.Duration total = java.time.Duration.ZERO;
            for (String name : names) {
                Endpoint endpoint = endpoints.get(name);
                if (endpoint != null) total = total.plus(endpoint.timeout());
            }
            if (names.size() > 1 && total.compareTo(exchange) > 0) {
                slow.add("%s (%s : %ds cumulés)".formatted(task, String.join(" → ", names), total.toSeconds()));
            }
        });
        return slow.stream().sorted().toList();
    }

    public record Endpoint(
            Provider provider,
            String baseUrl,
            String apiKey,
            String model,
            Duration timeout,
            Integer maxTokens,
            Double temperature,
            Capabilities capabilities,
            Map<String, Object> extraBody) {

        @ConstructorBinding
        public Endpoint {
            if (provider == null || model == null || model.isBlank()) {
                throw new IllegalArgumentException("Each model endpoint requires provider and model");
            }
            boolean local = provider == Provider.OLLAMA || provider == Provider.VLLM;
            if (baseUrl == null || baseUrl.isBlank()) {
                baseUrl = switch (provider) {
                    case OLLAMA -> "http://localhost:11434/v1";
                    case VLLM -> "http://localhost:8000/v1";
                    case OPENAI -> "https://api.openai.com/v1";
                    case OPENROUTER -> "https://openrouter.ai/api/v1";
                    case GEMINI -> "https://generativelanguage.googleapis.com/v1beta/openai";
                    case MISTRAL -> "https://api.mistral.ai/v1";
                    case ANTHROPIC -> "https://api.anthropic.com";
                };
            }
            URI uri = URI.create(baseUrl);
            if (uri.getHost() == null || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
                throw new IllegalArgumentException("Model endpoint must be an HTTP(S) URL without credentials or query");
            }
            if (apiKey == null || apiKey.isBlank()) {
                if (!local) throw new IllegalArgumentException("Hosted model endpoints require an API key");
                apiKey = "kex-local";
            }
            timeout = timeout == null ? Duration.ofSeconds(45) : timeout;
            maxTokens = maxTokens == null ? 4096 : maxTokens;
            temperature = temperature == null ? 0.2 : temperature;
            if (timeout.isNegative() || timeout.isZero() || maxTokens < 1
                    || !Double.isFinite(temperature) || temperature < 0 || temperature > 2) {
                throw new IllegalArgumentException("Invalid model timeout, max-tokens or temperature");
            }
            capabilities = capabilities == null ? Capabilities.FULL : capabilities;
            extraBody = extraBody == null ? Map.of() : Map.copyOf(extraBody);
        }

        public Endpoint(Provider provider, String baseUrl, String apiKey, String model,
                        Duration timeout, Integer maxTokens, Double temperature) {
            this(provider, baseUrl, apiKey, model, timeout, maxTokens, temperature, Capabilities.FULL, Map.of());
        }

        @Override
        public String toString() {
            return "Endpoint[provider=" + provider + ", model=" + model + ", apiKey=REDACTED]";
        }
    }
}
