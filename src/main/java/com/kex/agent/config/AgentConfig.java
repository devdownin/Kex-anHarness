// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.ConnectionTrackingToolNames;
import com.kex.agent.mcp.McpModernTraceContext;
import com.kex.agent.mcp.McpRuntimeProperties;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.tools.ToolInvocationPolicy;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class AgentConfig {

    /**
     * Spring Boot 4 auto-configure Jackson 3 ({@code tools.jackson}), tandis que le SDK MCP
     * s'appuie encore sur Jackson 2 ({@code com.fasterxml.jackson}). Ce mapper dédié conserve les
     * modules découverts sur le classpath, notamment celui de {@link java.time.Instant} utilisé
     * par l'historique de santé persistant.
     */
    @Bean
    @ConditionalOnMissingBean(ObjectMapper.class)
    ObjectMapper mcpObjectMapper() {
        return new ObjectMapper().findAndRegisterModules();
    }

    @Bean
    McpBearerTokenCustomizer mcpBearerTokenCustomizer(McpAuthProperties properties) {
        return new McpBearerTokenCustomizer(properties.effectiveTokens());
    }

    /** {@code skills/list} sur les connexions 2026-07-28, avec le même jeton que la connexion. */
    @Bean
    com.kex.agent.mcp.McpSkillsExtensionClient mcpSkillsExtensionClient(
            ObjectProvider<org.springframework.ai.mcp.client.common.autoconfigure.properties.McpStreamableHttpClientProperties> connections,
            McpBearerTokenCustomizer bearer, ObjectMapper objectMapper,
            ObjectProvider<McpToolCatalog> catalog) {
        return new com.kex.agent.mcp.McpSkillsExtensionClient(
                connections.getIfAvailable(org.springframework.ai.mcp.client.common.autoconfigure.properties.McpStreamableHttpClientProperties::new),
                bearer::headerFor, name -> java.util.Optional.ofNullable(catalog.getIfAvailable()).flatMap(found -> found.skillsTarget(name)), objectMapper,
                java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(10)).build(),
                java.time.Duration.ofSeconds(30));
    }

    /**
     * Ce que les connexions 2026-07-28 posent sur chaque requête : le jeton et le contexte de trace.
     * Leur transport ne lit que ce type de customizer, et l'autoconfiguration n'en prend qu'<em>un</em>
     * (les clients 2025 les composent tous) : sans le jeton, un serveur qui exige un Bearer répondrait
     * 401 dès la première requête ; sans la trace, il ouvrirait une trace détachée de celle de l'appel.
     */
    @Bean
    io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer mcpModernRequestCustomizer(
            McpBearerTokenCustomizer bearer) {
        var token = bearer.modern();
        var trace = McpTraceContextCustomizer.modern();
        return (request, headers, context) -> token.customize(request, headers, context)
                .then(trace.customize(request, headers, context));
    }

    /** Capture la trace de l'appelant pour les connexions 2026-07-28 (voir {@link McpModernTraceContext}). */
    @Bean
    McpModernTraceContext mcpModernTraceContext(Tracer tracer, Propagator propagator) {
        return new McpModernTraceContext(tracer, propagator);
    }

    /** Branche cette capture sur chaque client 2026-07-28 déclaré dans les propriétés Spring AI. */
    @Bean
    org.springframework.ai.mcp.customizer.McpClientCustomizer<io.modelcontextprotocol.modern.client.McpClient.SyncBuilder>
            mcpModernTraceCustomizer(McpModernTraceContext trace) {
        return (name, builder) -> builder.transportContextProvider(trace::capture);
    }

    /**
     * Un second bean {@link McpSyncHttpClientRequestCustomizer} : l'autoconfiguration de Spring AI
     * les compose tous par {@code ObjectProvider.orderedStream()}, il n'y a pas de bean unique à
     * remplacer.
     */
    @Bean
    McpSyncHttpClientRequestCustomizer mcpTraceContextCustomizer(Tracer tracer, Propagator propagator) {
        return new McpTraceContextCustomizer(tracer, propagator);
    }

    /**
     * Remplace le générateur de noms par défaut de Spring AI (son autoconfiguration s'efface devant
     * un bean de ce type) par un autre qui nomme à l'identique et retient la connexion de chaque
     * outil : voir {@link ConnectionTrackingToolNames}.
     */
    @Bean
    ConnectionTrackingToolNames mcpToolNamePrefixGenerator(com.kex.agent.tools.DeclaredToolHints hints) {
        return new ConnectionTrackingToolNames().withHints(hints);
    }

    /** ObjectProvider : le contexte doit démarrer même sans serveur MCP configuré. */
    @Bean
    McpToolCatalog mcpToolCatalog(ObjectProvider<List<McpSyncClient>> mcpSyncClients,
                                  ObjectProvider<List<org.springframework.ai.mcp.modern.client.SyncModernMcpConnection>> modernConnections,
                                  ObservationRegistry observationRegistry,
                                  CircuitBreakerRegistry circuitBreakerRegistry,
                                  RetryRegistry retryRegistry,
                                  MeterRegistry meterRegistry,
                                  ObjectMapper objectMapper,
                                  McpRuntimeProperties runtimeProperties,
                                  ToolInvocationPolicy policy) {
        return new McpToolCatalog(mcpSyncClients.getIfAvailable(List::of), modernConnections.getIfAvailable(List::of),
                observationRegistry,
                circuitBreakerRegistry, retryRegistry, meterRegistry, objectMapper, runtimeProperties, policy);
    }

    /**
     * Le convertisseur par défaut recopie tout le {@code ToolContext} dans le {@code _meta} envoyé
     * au serveur MCP : nos clés internes — dont le collecteur d'événements, non sérialisable —
     * partiraient sur le réseau. Elles sont filtrées, le reste passe pour les serveurs qui s'en
     * servent.
     */
    @Bean
    ToolContextToMcpMetaConverter toolContextToMcpMetaConverter() {
        return context -> {
            java.util.Map<String, Object> meta = context.getContext().entrySet().stream()
                    .filter(entry -> !entry.getKey().startsWith("kex.") && !"exchange".equals(entry.getKey()))
                    .collect(java.util.stream.Collectors.toMap(java.util.Map.Entry::getKey,
                            java.util.Map.Entry::getValue, (first, second) -> first, java.util.HashMap::new));
            // Le jeton d'avancement est celui de cet appel, jamais un autre qu'un contexte porterait.
            String token = com.kex.agent.mcp.ToolProgress.token(context.getContext());
            if (token != null) meta.put(com.kex.agent.mcp.ToolProgress.META_KEY, token);
            else meta.remove(com.kex.agent.mcp.ToolProgress.META_KEY);
            return meta;
        };
    }

    /** L'avancement des outils sur chaque connexion 2025 déclarée : voir {@link com.kex.agent.mcp.ToolProgress}. */
    @Bean
    org.springframework.ai.mcp.customizer.McpClientCustomizer<io.modelcontextprotocol.client.McpClient.SyncSpec>
            mcpProgressCustomizer() {
        return (name, spec) -> spec.progressConsumer(update -> com.kex.agent.mcp.ToolProgress.publish(
                update.progressToken(), update.progress(), update.total(), update.message()));
    }

    /**
     * Le même sur les connexions 2026-07-28 : le client y tire lui-même le jeton de la requête, et rend
     * l'avancement à l'appel qui l'a demandé.
     */
    @Bean
    org.springframework.ai.mcp.modern.client.SyncModernMcpToolCallCustomizer mcpModernProgressCustomizer() {
        return (connection, spec, context) -> {
            String token = context == null ? null : com.kex.agent.mcp.ToolProgress.token(context.getContext());
            return token == null ? spec : spec.progress(update -> com.kex.agent.mcp.ToolProgress.publish(token,
                    update.progress(), update.total(), update.message()));
        };
    }

    @Bean
    ChatMemory chatMemory(ChatMemoryRepository repository, AgentProperties properties,
                          com.kex.agent.harness.HarnessProperties harness, com.kex.agent.harness.ConversationLock locks) {
        if (harness.compaction().enabled()) return new com.kex.agent.harness.CompactingChatMemory(repository,
                locks, harness.compaction().maxHistoryCharacters());
        ChatMemory window = MessageWindowChatMemory.builder()
                .chatMemoryRepository(repository)
                .maxMessages(properties.maxHistoryMessages())
                .build();
        return properties.maxMessageCharacters() > 0
                ? new BoundedChatMemory(window, properties.maxMessageCharacters())
                : window;
    }

    /**
     * Les providers MCP sont interrogés à chaque requête (getToolCallbacks), donc un serveur
     * qui publie de nouveaux outils est pris en compte sans redémarrage.
     */
    @Bean
    ChatClient agentChatClient(ChatClient.Builder builder,
                               ChatMemory chatMemory,
                               ObjectProvider<Advisor> declaredAdvisors,
                               AgentProperties properties) {

        List<Advisor> advisors = new ArrayList<>();
        advisors.add(MessageChatMemoryAdvisor.builder(chatMemory).build());
        // Les advisors déclarés en beans — dont le QuestionAnswerAdvisor quand la connaissance
        // est activée — s'ajoutent sans que cette méthode ait à les connaître.
        declaredAdvisors.orderedStream().forEach(advisors::add);
        if (properties.logInteractions()) {
            advisors.add(new SimpleLoggerAdvisor());
        }

        // Les callbacks sont fournis par AgentService par requête : une liste restreinte ou vide
        // ne doit jamais être complétée par des outils implicites du ChatClient.
        return builder
                .defaultSystem(properties.systemPrompt())
                .defaultAdvisors(advisors)
                .build();
    }
}
