// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.ArrayList;
import java.util.List;

import com.kex.agent.mcp.ConnectionTrackingToolNames;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.memory.MemoryTools;
import com.kex.agent.tools.ToolInvocationPolicy;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.mcp.modern.client.SyncModernMcpConnection;
import org.springframework.ai.mcp.modern.client.SyncModernMcpToolCallCustomizer;
import org.springframework.ai.mcp.modern.client.SyncModernMcpToolCallbackProvider;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Catalogue réévalué par requête, sans outils par défaut qui contourneraient la sélection. */
@Component
public class AgentToolRegistry {

    private static final Logger log = LoggerFactory.getLogger(AgentToolRegistry.class);

    private final ObjectProvider<ToolCallbackProvider> providers;
    private final ObjectProvider<MemoryTools> memory;
    private final CircuitBreakerRegistry circuitBreakers;
    private final ToolInvocationPolicy policy;
    private final ObjectProvider<ConnectionTrackingToolNames> toolNames;
    private final com.kex.agent.tools.ToolReadCache cache;
    private ObjectProvider<com.kex.agent.investigation.InvestigationMemoryTools> investigationMemory;
    private ObjectProvider<List<McpSyncClient>> mcpSyncClients;
    private ObjectProvider<List<SyncModernMcpConnection>> modernConnections;
    private ObjectProvider<SyncModernMcpToolCallCustomizer> modernCallCustomizer;
    private ObjectProvider<ToolContextToMcpMetaConverter> metaConverter;
    private ObjectProvider<McpToolCatalog> catalog;

    public AgentToolRegistry(ObjectProvider<ToolCallbackProvider> providers, ObjectProvider<MemoryTools> memory,
                             CircuitBreakerRegistry circuitBreakers, ToolInvocationPolicy policy) {
        this(providers, memory, circuitBreakers, policy, null, com.kex.agent.tools.ToolReadCache.disabled());
    }

    @Autowired
    public AgentToolRegistry(ObjectProvider<ToolCallbackProvider> providers, ObjectProvider<MemoryTools> memory,
                             CircuitBreakerRegistry circuitBreakers, ToolInvocationPolicy policy,
                             ObjectProvider<ConnectionTrackingToolNames> toolNames,
                             com.kex.agent.tools.ToolReadCache cache) {
        this.cache = cache;
        this.providers = providers;
        this.memory = memory;
        this.circuitBreakers = circuitBreakers;
        this.policy = policy;
        this.toolNames = toolNames;
    }

    /** Outils de mémoire d'investigation, présents seulement quand le moteur est allumé. */
    @Autowired(required = false)
    public void setInvestigationMemory(ObjectProvider<com.kex.agent.investigation.InvestigationMemoryTools> tools) {
        this.investigationMemory = tools;
    }

    /** Clients MCP bruts (2025 et 2026) utilisés pour isoler une connexion défaillante sans bloquer les autres. */
    @Autowired(required = false)
    void setMcpSyncFallback(ObjectProvider<List<McpSyncClient>> mcpSyncClients,
                            ObjectProvider<List<SyncModernMcpConnection>> modernConnections,
                            ObjectProvider<SyncModernMcpToolCallCustomizer> modernCallCustomizer,
                            ObjectProvider<ToolContextToMcpMetaConverter> metaConverter) {
        this.mcpSyncClients = mcpSyncClients;
        this.modernConnections = modernConnections;
        this.modernCallCustomizer = modernCallCustomizer;
        this.metaConverter = metaConverter;
    }

    /** Le catalogue ouvre les connexions sous un délai borné et retient pourquoi l'une manque. */
    @Autowired(required = false)
    void setCatalog(ObjectProvider<McpToolCatalog> catalog) {
        this.catalog = catalog;
    }

    /**
     * Le disjoncteur de la connexion dont l'outil vient — le même que celui de l'appel direct du
     * catalogue —, ou à défaut le disjoncteur commun : un outil dont la connexion est inconnue ne
     * doit pas rester sans protection.
     */
    private CircuitBreaker breakerFor(String toolName) {
        ConnectionTrackingToolNames names = toolNames == null ? null : toolNames.getIfAvailable();
        return names == null ? circuitBreakers.circuitBreaker("mcp-tool")
                : names.connectionOf(toolName)
                        .map(connection -> circuitBreakers.circuitBreaker(McpToolCatalog.circuitBreakerName(connection)))
                        .orElseGet(() -> circuitBreakers.circuitBreaker("mcp-tool"));
    }

    public ToolCallback[] callbacks() {
        List<ToolCallback> result = new ArrayList<>();
        // Avant tout listing : le provider de Spring AI ouvrirait lui-même les connexions fermées, une par
        // une, et attendrait le délai entier de chacune.
        McpToolCatalog connections = catalog == null ? null : catalog.getIfAvailable();
        if (connections != null) connections.initializePending();
        providers.orderedStream().forEach(provider -> collectProviderCallbacks(provider, result));
        // Les outils mémoire disposent déjà de leur collecteur interne, d'où recordCalls=false.
        memory.stream().forEach(tools -> result.addAll(List.of(new RecordingToolCallbackProvider(
                ToolCallbackProvider.from(ToolCallbacks.from(tools)), circuitBreakers.circuitBreaker("local-tool"), policy, false).getToolCallbacks())));
        if (investigationMemory != null) {
            investigationMemory.stream().forEach(tools -> result.addAll(List.of(new RecordingToolCallbackProvider(
                    ToolCallbackProvider.from(ToolCallbacks.from(tools)), circuitBreakers.circuitBreaker("local-tool"), policy, false)
                    .getToolCallbacks())));
        }
        return result.stream().filter(tool -> !policy.isWithheldFromModel(tool.getToolDefinition().name()))
                .toArray(ToolCallback[]::new);
    }

    private void collectProviderCallbacks(ToolCallbackProvider provider, List<ToolCallback> target) {
        // Un seul provider porte les deux époques du protocole : une connexion absente se contourne pour toutes.
        boolean isolable = provider instanceof SyncMcpToolCallbackProvider
                && (mcpSyncClients != null || modernConnections != null);
        if (isolable && anyConnectionMissing()) {
            collectPerConnection(target);
            return;
        }
        try {
            List<ToolCallback> listed = List.of(
                    new RecordingToolCallbackProvider(provider, this::breakerFor, policy, true, cache).getToolCallbacks());
            target.addAll(listed);
            // Le provider groupé écarte sans rien dire une connexion 2026 en échec : seules celles dont un
            // outil est revenu sont tenues pour rétablies.
            ConnectionTrackingToolNames names = toolNames == null ? null : toolNames.getIfAvailable();
            if (isolable && names != null) {
                listed.stream().flatMap(tool -> names.connectionOf(tool.getToolDefinition().name()).stream())
                        .distinct().forEach(this::discoverySucceeded);
            }
        }
        catch (RuntimeException ex) {
            if (isolable) {
                log.warn("Échec groupé du provider MCP ({}) ; bascule en collecte isolée par client", ex.getMessage());
                collectPerConnection(target);
                return;
            }
            log.warn("Impossible de lister les outils du provider {} : {}",
                    provider.getClass().getSimpleName(), ex.getMessage());
        }
    }

    private void collectPerConnection(List<ToolCallback> target) {
        ConnectionTrackingToolNames names = toolNames == null ? null : toolNames.getIfAvailable();
        ToolContextToMcpMetaConverter converter = metaConverter == null ? null : metaConverter.getIfAvailable();

        List<McpSyncClient> clients = mcpSyncClients == null ? List.of() : mcpSyncClients.getIfAvailable(List::of);
        for (McpSyncClient client : clients) {
            String connection = McpToolCatalog.connectionName(client.getClientInfo());
            if (missing(connection)) continue;
            try {
                var builder = SyncMcpToolCallbackProvider.builder().mcpClients(List.of(client));
                if (names != null) {
                    builder.toolNamePrefixGenerator(names);
                }
                if (converter != null) {
                    builder.toolContextToMcpMetaConverter(converter);
                }
                target.addAll(List.of(new RecordingToolCallbackProvider(
                        builder.build(), this::breakerFor, policy, true, cache).getToolCallbacks()));
                discoverySucceeded(connection);
            }
            catch (RuntimeException clientEx) {
                discoveryFailed(connection, clientEx);
            }
        }

        List<SyncModernMcpConnection> modern = modernConnections == null
                ? List.of() : modernConnections.getIfAvailable(List::of);
        SyncModernMcpToolCallCustomizer customizer = modernCallCustomizer == null
                ? null : modernCallCustomizer.getIfAvailable();
        for (SyncModernMcpConnection conn : modern) {
            String connection = conn.info() != null ? conn.info().name() : "unknown";
            if (missing(connection)) continue;
            try {
                var builder = SyncModernMcpToolCallbackProvider.builder().connection(conn);
                if (names != null) {
                    builder.toolNamePrefixGenerator(names);
                }
                if (converter != null) {
                    builder.toolContextToMcpMetaConverter(converter);
                }
                if (customizer != null) {
                    builder.toolCallCustomizer(customizer);
                }
                target.addAll(List.of(new RecordingToolCallbackProvider(
                        builder.build(), this::breakerFor, policy, true, cache).getToolCallbacks()));
                discoverySucceeded(connection);
            }
            catch (RuntimeException modernEx) {
                discoveryFailed(connection, modernEx);
            }
        }
    }

    private boolean missing(String connection) {
        McpToolCatalog connections = catalog == null ? null : catalog.getIfAvailable();
        return connections != null && !connections.isReady(connection);
    }

    private boolean anyConnectionMissing() {
        List<McpSyncClient> clients = mcpSyncClients == null ? List.of() : mcpSyncClients.getIfAvailable(List::of);
        List<SyncModernMcpConnection> modern = modernConnections == null
                ? List.of() : modernConnections.getIfAvailable(List::of);
        return clients.stream().anyMatch(client -> missing(McpToolCatalog.connectionName(client.getClientInfo())))
                || modern.stream().anyMatch(conn -> conn.info() != null && missing(conn.info().name()));
    }

    private void discoverySucceeded(String connection) {
        McpToolCatalog connections = catalog == null ? null : catalog.getIfAvailable();
        if (connections != null) connections.discoverySucceeded(connection);
    }

    private void discoveryFailed(String connection, RuntimeException failure) {
        log.warn("Connexion MCP « {} » indisponible lors de la découverte des outils : {}", connection, failure.getMessage());
        McpToolCatalog connections = catalog == null ? null : catalog.getIfAvailable();
        if (connections != null) connections.discoveryFailed(connection, failure);
    }
}
