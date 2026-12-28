// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.kex.agent.knowledge.KnowledgeProperties;
import com.kex.agent.supervision.ModelAvailability;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Lit la configuration du modèle dans l'{@code Environment} résolu.
 *
 * <p>Une seule implémentation pour la console et pour l'avertissement de démarrage : deux lectures
 * séparées finiraient par diverger, et un écran qui contredit les logs fait douter des deux.
 */
@Service
public class LlmViewService implements ModelAvailability {

    static final String ANTHROPIC = "anthropic";
    static final String OPENAI = "openai";

    private static final String OPENROUTER_HOST = "openrouter.ai";
    private static final String OPENAI_HOST = "api.openai.com";
    private static final String GEMINI_HOST = "generativelanguage.googleapis.com";
    private static final String MISTRAL_HOST = "api.mistral.ai";

    private final Environment environment;
    private final AgentProperties agent;
    private final KnowledgeProperties knowledge;
    private final LocalModelProperties local;
    // Le modèle principal, pas RoutingChatModel par son type : avec la compaction active, le
    // post-processeur de BudgetConfig l'enveloppe, et une recherche par type ne le trouvait plus.
    private final ObjectProvider<ChatModel> primaryModel;

    LlmViewService(Environment environment, AgentProperties agent, KnowledgeProperties knowledge,
                   LocalModelProperties local) {
        this(environment, agent, knowledge, local, null);
    }

    @Autowired
    LlmViewService(Environment environment, AgentProperties agent, KnowledgeProperties knowledge,
                   LocalModelProperties local, ObjectProvider<ChatModel> primaryModel) {
        this.environment = environment;
        this.agent = agent;
        this.knowledge = knowledge;
        this.local = local;
        this.primaryModel = primaryModel;
    }

    private RoutingChatModel router() {
        return primaryModel == null ? null : RoutingChatModel.find(primaryModel.getIfUnique());
    }

    public LlmView describe() {
        if (routingEnabled()) return describeRouting();
        String provider = provider();
        String baseUrl = switch (provider) {
            case ANTHROPIC -> safeUrl(environment.getProperty("spring.ai.anthropic.base-url"));
            case OPENAI -> safeUrl(environment.getProperty("spring.ai.openai.base-url"));
            default -> null;
        };
        String variable = apiKeyVariable(provider, baseUrl);
        Boolean keyPresent = keyPresent(provider);
        // Deux faits distincts. `gateway` : un point d'accès compatible OpenAI autre qu'un
        // fournisseur direct (OpenAI, Google Gemini, Mistral AI), dont la console lit le catalogue
        // — un llama-server local en a un aussi. `local` : il est sur cette machine ou ce réseau,
        // et rien n'y transite par un tiers. Confondus, un serveur local était annoncé comme un
        // tiers par lequel les prompts quittent la machine ; séparés de travers, il perdait son
        // catalogue. L'avertissement qui ne se trompe pas est celui qu'on continue de lire.
        boolean directVendor = hostIs(baseUrl, OPENAI_HOST)
                || hostIs(baseUrl, GEMINI_HOST)
                || hostIs(baseUrl, MISTRAL_HOST);
        boolean gateway = OPENAI.equals(provider) && localProvider() == null && !directVendor;
        boolean local = gateway && isPrivateHost(baseUrl);

        List<String> warnings = new ArrayList<>();
        if (Boolean.FALSE.equals(keyPresent)) {
            warnings.add("Aucune clé pour le fournisseur retenu : chaque échange échouera. "
                    + "Définir " + variable + ", puis redémarrer l'agent.");
        }
        if (keyPresent == null) {
            warnings.add("Fournisseur « " + provider + " » : sa configuration n'est pas lue ici. "
                    + "Ce que cet écran n'affiche pas n'est pas absent, il n'a pas été regardé.");
        }
        if (gateway && !local) {
            warnings.add("Passerelle hébergée : les prompts, l'historique de conversation et les "
                    + "résultats d'outils — donc le contenu des messages Kafka lus — quittent la "
                    + "machine et transitent par un tiers avant d'atteindre le modèle.");
        }
        if (agent.logInteractions()) {
            warnings.add("kex.agent.log-interactions est actif : prompts et réponses sont écrits "
                    + "dans les journaux. À réserver au débogage.");
        }

        return new LlmView(provider, label(provider, baseUrl), model(provider), baseUrl, gateway, local,
                keyPresent, variable, integer(provider, "max-tokens"), decimal(provider, "temperature"),
                environment.getProperty("spring.ai.tools.limits.max-total-tool-calls", Integer.class),
                environment.getProperty("spring.ai.tools.limits.on-limit-exceeded"),
                agent.requestTimeout().toString(), agent.maxHistoryMessages(), agent.logInteractions(),
                environment.getProperty("spring.ai.model.embedding", "none"), knowledge.enabled(),
                agent.systemPrompt(), List.copyOf(warnings));
    }

    /**
     * Lecture étroite pour la supervision, qui ne doit pas se déclarer opérationnelle quand aucun
     * échange ne peut aboutir. Recalculée à chaque appel : une clé posée par variable
     * d'environnement ne change pas à chaud, mais figer la réponse ferait mentir l'indicateur si
     * jamais elle le pouvait.
     */
    @Override
    public boolean keyKnownMissing() {
        if (routingEnabled()) return false; // Endpoint credentials are validated during binding.
        return Boolean.FALSE.equals(keyPresent(provider()));
    }

    private boolean routingEnabled() {
        return environment.getProperty("kex.models.enabled", Boolean.class, false);
    }

    private static boolean isHosted(LlmRoutingProperties.Provider provider) {
        return provider == LlmRoutingProperties.Provider.OPENAI
                || provider == LlmRoutingProperties.Provider.ANTHROPIC
                || provider == LlmRoutingProperties.Provider.OPENROUTER
                || provider == LlmRoutingProperties.Provider.GEMINI
                || provider == LlmRoutingProperties.Provider.MISTRAL;
    }

    private LlmView describeRouting() {
        LlmRoutingProperties routing = Binder.get(environment).bind("kex.models", LlmRoutingProperties.class).get();
        List<String> route = routing.route(LlmRoutingProperties.Task.CHAT);
        LlmRoutingProperties.Endpoint endpoint = routing.endpoints().get(route.getFirst());
        boolean hosted = isHosted(endpoint.provider());
        List<String> warnings = new ArrayList<>();
        warnings.add("Routage par tâche actif ; route CHAT : " + String.join(" → ", route)
                + ". Les autres routes sont définies dans kex.models.routes.");
        if (routing.endpoints().values().stream().anyMatch(value -> isHosted(value.provider()))) {
            warnings.add("Des fournisseurs hébergés sont configurés : une bascule peut leur transmettre les prompts et résultats d'outils.");
        }
        if (agent.logInteractions()) warnings.add("kex.agent.log-interactions est actif : prompts et réponses sont journalisés.");
        List<String> slow = routing.routesBeyond(agent.requestTimeout());
        if (!slow.isEmpty()) warnings.add("Délais cumulés au-delà de kex.agent.request-timeout ("
                + agent.requestTimeout().toSeconds() + " s) : la dernière destination de secours serait coupée — "
                + String.join(", ", slow) + ".");
        RoutingChatModel router = router();
        Map<String, String> circuitStates = router == null ? Map.of() : router.endpointCircuitStates();
        Map<String, List<String>> routes = new LinkedHashMap<>();
        routing.routes().forEach((task, list) -> routes.put(task.name(), list));
        List<LlmView.RoutingEndpointView> endpoints = new ArrayList<>();
        routing.endpoints().forEach((name, ep) -> {
            LlmRoutingProperties.Capabilities caps = ep.capabilities() == null
                    ? LlmRoutingProperties.Capabilities.FULL : ep.capabilities();
            LlmRoutingProperties.CapabilityTier tier = caps.tier() == null
                    ? LlmRoutingProperties.CapabilityTier.MID : caps.tier();
            endpoints.add(new LlmView.RoutingEndpointView(
                    name, ep.provider().name(), ep.model(), safeUrl(ep.baseUrl()),
                    caps.toolCalling(), caps.structuredOutput(), caps.streaming(),
                    caps.maxContextTokens(), circuitStates.getOrDefault(name, "UNKNOWN"), tier.name()));
        });
        LlmView.ShadowView shadowView = routing.shadow() != null && routing.shadow().enabled()
                ? new LlmView.ShadowView(true, routing.shadow().endpoint(), routing.shadow().sampleRate(),
                        routing.shadow().tasks().stream().map(Enum::name).sorted().toList())
                : new LlmView.ShadowView(false, null, 0.0, List.of());
        LlmView.CanaryView canaryView = routing.canary() != null && routing.canary().active()
                ? new LlmView.CanaryView(true, routing.canary().endpoint(), routing.canary().ratio(),
                        routing.canary().tenants().stream().sorted().toList(),
                        routing.canary().tasks().stream().map(Enum::name).sorted().toList())
                : new LlmView.CanaryView(false, null, 0.0, List.of(), List.of());
        LlmView.RoutingView routingView = new LlmView.RoutingView(
                routing.localOnly(),
                routing.allowedPrivateHosts().stream().sorted().toList(),
                routes,
                endpoints,
                router == null ? List.of() : router.recentShadowSamples(),
                shadowView,
                canaryView);
        return new LlmView("routing", "Routage par tâche", endpoint.model(), safeUrl(endpoint.baseUrl()), hosted,
                false, true, "kex.models.endpoints.<nom>.api-key", endpoint.maxTokens(), endpoint.temperature(),
                environment.getProperty("spring.ai.tools.limits.max-total-tool-calls", Integer.class),
                environment.getProperty("spring.ai.tools.limits.on-limit-exceeded"),
                agent.requestTimeout().toString(), agent.maxHistoryMessages(), agent.logInteractions(),
                environment.getProperty("spring.ai.model.embedding", "none"), knowledge.enabled(),
                agent.systemPrompt(), List.copyOf(warnings), routingView);
    }

    private String localProvider() {
        String provider = local.localProvider();
        return "ollama".equals(provider) || "vllm".equals(provider) ? provider : null;
    }

    String provider() {
        return environment.getProperty("spring.ai.model.chat", ANTHROPIC);
    }

    /**
     * La variable d'environnement qui alimente la clé du fournisseur retenu : OpenAI direct lit
     * {@code OPENAI_API_KEY}, Google Gemini {@code GEMINI_API_KEY}, Mistral AI
     * {@code MISTRAL_API_KEY}, OpenRouter (et toute autre passerelle hébergée)
     * {@code OPENROUTER_API_KEY}. Nommer la mauvaise variable enverrait poser une variable que rien
     * ne lit.
     */
    String apiKeyVariable(String provider) {
        return apiKeyVariable(provider,
                OPENAI.equals(provider) ? safeUrl(environment.getProperty("spring.ai.openai.base-url")) : null);
    }

    private String apiKeyVariable(String provider, String baseUrl) {
        return switch (provider) {
            case ANTHROPIC -> "ANTHROPIC_API_KEY";
            case OPENAI -> {
                if (localProvider() != null) {
                    yield localProvider().toUpperCase(java.util.Locale.ROOT) + "_API_KEY (facultative)";
                }
                if (hostIs(baseUrl, OPENAI_HOST)) yield "OPENAI_API_KEY";
                if (hostIs(baseUrl, GEMINI_HOST)) yield "GEMINI_API_KEY";
                if (hostIs(baseUrl, MISTRAL_HOST)) yield "MISTRAL_API_KEY";
                yield "OPENROUTER_API_KEY";
            }
            default -> null;
        };
    }

    Boolean keyPresent(String provider) {
        return switch (provider) {
            case ANTHROPIC -> StringUtils.hasText(environment.getProperty("spring.ai.anthropic.api-key"));
            case OPENAI -> StringUtils.hasText(environment.getProperty("spring.ai.openai.api-key"));
            default -> null;
        };
    }

    private String model(String provider) {
        return switch (provider) {
            case ANTHROPIC -> environment.getProperty("spring.ai.anthropic.chat.options.model");
            case OPENAI -> environment.getProperty("spring.ai.openai.chat.options.model");
            default -> null;
        };
    }

    private Integer integer(String provider, String option) {
        return option(provider, option, Integer.class);
    }

    private Double decimal(String provider, String option) {
        return option(provider, option, Double.class);
    }

    private <T> T option(String provider, String option, Class<T> type) {
        return switch (provider) {
            case ANTHROPIC -> environment.getProperty("spring.ai.anthropic.chat.options." + option, type);
            case OPENAI -> environment.getProperty("spring.ai.openai.chat.options." + option, type);
            default -> null;
        };
    }

    private String label(String provider, String baseUrl) {
        return switch (provider) {
            case ANTHROPIC -> "Anthropic";
            case OPENAI -> {
                if ("ollama".equals(localProvider())) yield "Ollama (API locale)";
                if ("vllm".equals(localProvider())) yield "vLLM (API locale)";
                if (hostIs(baseUrl, OPENROUTER_HOST)) yield "OpenRouter";
                if (hostIs(baseUrl, OPENAI_HOST)) yield "OpenAI";
                if (hostIs(baseUrl, GEMINI_HOST)) yield "Google Gemini";
                if (hostIs(baseUrl, MISTRAL_HOST)) yield "Mistral AI";
                yield isPrivateHost(baseUrl) ? "API locale compatible OpenAI" : "Passerelle compatible OpenAI";
            }
            default -> provider;
        };
    }

    /**
     * Vrai quand l'hôte de la base d'URL ne peut pas être un service public : boucle locale, adresse
     * privée ou de lien local, nom sans point (un service Docker ou Compose, comme {@code llama-cpp}),
     * ou suffixe réservé aux réseaux internes. Lu sur la chaîne seule : aucune résolution DNS, qui
     * ferait dépendre l'écran du réseau et d'un nom qu'un tiers peut faire pointer où il veut.
     */
    static boolean isPrivateHost(String baseUrl) {
        if (!StringUtils.hasText(baseUrl)) return false;
        String host;
        try {
            host = URI.create(baseUrl).getHost();
        }
        catch (IllegalArgumentException ex) {
            return false;
        }
        if (host == null) return false;
        host = host.toLowerCase(java.util.Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".internal") || host.endsWith(".lan") || host.endsWith(".svc")
                || host.endsWith(".cluster.local")) {
            return true;
        }
        if (host.contains(":")) { // IPv6 littéral : boucle locale, adresse unique locale (fc00::/7), lien local
            return host.equals("::1") || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80");
        }
        java.util.regex.Matcher ipv4 = java.util.regex.Pattern
                .compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").matcher(host);
        if (ipv4.matches()) {
            int a = Integer.parseInt(ipv4.group(1));
            int b = Integer.parseInt(ipv4.group(2));
            return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b >= 16 && b <= 31)
                    || (a == 169 && b == 254);
        }
        return !host.contains("."); // nom sans point : un service du réseau local, jamais un domaine public
    }

    /** Une base d'URL absente vaut le point d'accès du fournisseur : l'appel est direct. */
    private static boolean hostIs(String baseUrl, String host) {
        if (!StringUtils.hasText(baseUrl)) return OPENAI_HOST.equals(host);
        try {
            String actual = URI.create(baseUrl).getHost();
            return actual != null && (actual.equals(host) || actual.endsWith("." + host));
        }
        catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /**
     * Une base d'URL peut porter des identifiants en {@code userinfo} — {@code https://jeton@hote/} —
     * et une chaîne de requête peut porter une clé. L'écran ne rend que schéma, hôte, port et
     * chemin ; ce qui ne se relit pas est dit illisible plutôt que recopié au hasard.
     */
    private static String safeUrl(String baseUrl) {
        if (!StringUtils.hasText(baseUrl)) return null;
        try {
            URI uri = new URI(baseUrl);
            if (uri.getHost() == null) return "(illisible)";
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(), uri.getPath(), null, null)
                    .toString();
        }
        catch (URISyntaxException ex) {
            return "(illisible)";
        }
    }
}
