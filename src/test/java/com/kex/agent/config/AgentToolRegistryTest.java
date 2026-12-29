// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.memory.MemoryTools;
import com.kex.agent.tools.ToolControlProperties;
import com.kex.agent.tools.ToolInvocationPolicy;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.mcp.ToolContextToMcpMetaConverter;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentToolRegistryTest {

    @Test
    @SuppressWarnings("unchecked")
    void redecouvre_les_providers_et_applique_les_regles_avant_delegation() {
        ToolCallback delegate = mock(ToolCallback.class);
        when(delegate.getToolDefinition()).thenReturn(DefaultToolDefinition.builder()
                .name("read_lag").description("read").inputSchema("{}").build());
        ObjectProvider<ToolCallbackProvider> providers = mock(ObjectProvider.class);
        when(providers.orderedStream()).thenAnswer(ignored -> Stream.of(ToolCallbackProvider.from(delegate)));
        ObjectProvider<MemoryTools> memory = mock(ObjectProvider.class);
        when(memory.stream()).thenAnswer(ignored -> Stream.empty());
        AgentToolRegistry registry = new AgentToolRegistry(providers, memory, CircuitBreakerRegistry.ofDefaults(),
                policy(Map.of("read_lag", new ToolControlProperties.Rule(false, true,
                        Map.of("/topic", Set.of("orders")), Map.of()))));
        assertThat(registry.callbacks()).hasSize(1);
        assertThatThrownBy(() -> registry.callbacks()[0].call("{\"topic\":\"private\"}"))
                .isInstanceOf(SecurityException.class);
        verify(delegate, never()).call("{\"topic\":\"private\"}");
        verify(providers, org.mockito.Mockito.times(2)).orderedStream();
    }

    @Test
    @SuppressWarnings("unchecked")
    void un_outil_declare_destructeur_n_atteint_le_modele_que_si_une_regle_le_classe() {
        com.kex.agent.tools.DeclaredToolHints hints = new com.kex.agent.tools.DeclaredToolHints();
        List<ToolCallback> delegates = Stream.of("drop_topic", "reset_offsets", "purge_queue", "add_note", "read_lag")
                .map(name -> {
                    ToolCallback tool = mock(ToolCallback.class);
                    when(tool.getToolDefinition()).thenReturn(DefaultToolDefinition.builder()
                            .name(name).description("x").inputSchema("{}").build());
                    when(tool.call("{}")).thenReturn("fait");
                    return tool;
                }).toList();
        ObjectProvider<ToolCallbackProvider> providers = mock(ObjectProvider.class);
        when(providers.orderedStream()).thenAnswer(ignored -> Stream.of(ToolCallbackProvider.from(delegates)));
        ObjectProvider<MemoryTools> memory = mock(ObjectProvider.class);
        when(memory.stream()).thenAnswer(ignored -> Stream.empty());
        ToolInvocationPolicy policy = policy(Map.of(
                "reset_offsets", new ToolControlProperties.Rule(false, false, Map.of(), Map.of()),
                "purge_queue", new ToolControlProperties.Rule(false, true, Map.of(), Map.of())));
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(policy, "hints", hints);
        AgentToolRegistry registry = new AgentToolRegistry(providers, memory, CircuitBreakerRegistry.ofDefaults(), policy);
        for (String name : List.of("drop_topic", "reset_offsets", "purge_queue")) hints.record(name, false, true);
        hints.record("add_note", false, false);

        // Sans règle, ou avec une règle écrite quand l'outil était une lecture : retiré.
        assertThat(registry.callbacks()).extracting(callback -> callback.getToolDefinition().name())
                .containsExactly("reset_offsets", "add_note", "read_lag");
        assertThat(policy.isDenied("drop_topic")).as("l'appel direct d'un ADMIN reste possible").isFalse();

        // Le serveur change la nature d'un outil après l'envoi de la liste : l'appel est refusé quand même.
        ToolCallback readLag = registry.callbacks()[2];
        assertThat(readLag.call("{}")).contains("fait");
        hints.record("read_lag", false, null);
        assertThatThrownBy(() -> readLag.call("{}")).isInstanceOf(SecurityException.class);
        verify(delegates.get(4), org.mockito.Mockito.times(1)).call("{}");
    }

    @Test
    @SuppressWarnings("unchecked")
    void les_regles_de_refus_couvrent_aussi_les_outils_locaux_de_memoire() {
        ObjectProvider<ToolCallbackProvider> providers = mock(ObjectProvider.class);
        when(providers.orderedStream()).thenAnswer(ignored -> Stream.empty());
        ObjectProvider<MemoryTools> memory = mock(ObjectProvider.class);
        MemoryTools memoryTools = mock(MemoryTools.class);
        when(memory.stream()).thenAnswer(ignored -> Stream.of(memoryTools));
        AgentToolRegistry registry = new AgentToolRegistry(providers, memory, CircuitBreakerRegistry.ofDefaults(),
                policy(Map.of("remember_fact", new ToolControlProperties.Rule(true, false, Map.of(), Map.of()))));
        assertThat(registry.callbacks()).extracting(callback -> callback.getToolDefinition().name())
                .containsExactly("recall_facts");
    }

    @Test
    @SuppressWarnings("unchecked")
    void les_outils_de_memoire_dinvestigation_sajoutent_quand_le_moteur_est_allume() {
        ObjectProvider<ToolCallbackProvider> providers = mock(ObjectProvider.class);
        when(providers.orderedStream()).thenAnswer(ignored -> Stream.empty());
        ObjectProvider<MemoryTools> memory = mock(ObjectProvider.class);
        when(memory.stream()).thenAnswer(ignored -> Stream.empty());
        ObjectProvider<com.kex.agent.investigation.InvestigationMemoryTools> investigation = mock(ObjectProvider.class);
        var tools = mock(com.kex.agent.investigation.InvestigationMemoryTools.class);
        when(investigation.stream()).thenAnswer(ignored -> Stream.of(tools));
        AgentToolRegistry registry = new AgentToolRegistry(providers, memory, CircuitBreakerRegistry.ofDefaults(),
                policy(Map.of()));
        assertThat(registry.callbacks()).isEmpty();
        registry.setInvestigationMemory(investigation);
        assertThat(registry.callbacks()).extracting(callback -> callback.getToolDefinition().name())
                .containsExactlyInAnyOrder("memory_search_similar_incidents", "memory_get_validated_runbook",
                        "memory_get_topology");
    }

    @Test
    @SuppressWarnings("unchecked")
    void un_provider_en_echec_nempeche_pas_les_autres_de_fournir_leurs_outils() {
        ToolCallbackProvider failing = mock(ToolCallbackProvider.class);
        when(failing.getToolCallbacks()).thenThrow(new RuntimeException("connexion refusée"));
        ToolCallback healthyTool = mock(ToolCallback.class);
        when(healthyTool.getToolDefinition()).thenReturn(DefaultToolDefinition.builder()
                .name("read_lag").description("read").inputSchema("{}").build());
        ObjectProvider<ToolCallbackProvider> providers = mock(ObjectProvider.class);
        when(providers.orderedStream()).thenAnswer(ignored -> Stream.of(failing, ToolCallbackProvider.from(healthyTool)));
        ObjectProvider<MemoryTools> memory = mock(ObjectProvider.class);
        when(memory.stream()).thenAnswer(ignored -> Stream.empty());

        AgentToolRegistry registry = new AgentToolRegistry(providers, memory, CircuitBreakerRegistry.ofDefaults(),
                policy(Map.of()));
        assertThat(registry.callbacks()).extracting(callback -> callback.getToolDefinition().name())
                .containsExactly("read_lag");
    }

    @Test
    @SuppressWarnings("unchecked")
    void un_client_mcp_injoignable_nisole_pas_les_autres_clients_mcp() {
        SyncMcpToolCallbackProvider groupProvider = mock(SyncMcpToolCallbackProvider.class);
        when(groupProvider.getToolCallbacks()).thenThrow(new RuntimeException("Client failed to initialize listing tools"));
        ObjectProvider<ToolCallbackProvider> providers = mock(ObjectProvider.class);
        when(providers.orderedStream()).thenAnswer(ignored -> Stream.of(groupProvider));
        ObjectProvider<MemoryTools> memory = mock(ObjectProvider.class);
        when(memory.stream()).thenAnswer(ignored -> Stream.empty());

        McpSyncClient broken = mock(McpSyncClient.class);
        when(broken.getClientInfo()).thenReturn(new McpSchema.Implementation("myarchitec", "1.0"));
        when(broken.listTools()).thenThrow(new RuntimeException("connect refused"));

        McpSyncClient healthy = mock(McpSyncClient.class);
        when(healthy.getClientInfo()).thenReturn(new McpSchema.Implementation("kafka-explorer", "1.0"));
        when(healthy.getServerInfo()).thenReturn(new McpSchema.Implementation("explorer", "1.0"));
        when(healthy.getClientCapabilities()).thenReturn(McpSchema.ClientCapabilities.builder().build());
        when(healthy.getServerCapabilities()).thenReturn(McpSchema.ServerCapabilities.builder().build());
        McpSchema.Tool topicTool = McpSchema.Tool.builder()
                .name("kex_list_topics")
                .description("List topics")
                .inputSchema(Map.of("type", "object"))
                .build();
        when(healthy.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(topicTool), null));

        ObjectProvider<List<McpSyncClient>> clientsProvider = mock(ObjectProvider.class);
        when(clientsProvider.getIfAvailable(any())).thenReturn(List.of(broken, healthy));
        ObjectProvider<ToolContextToMcpMetaConverter> converterProvider = mock(ObjectProvider.class);
        when(converterProvider.getIfAvailable()).thenReturn(null);

        AgentToolRegistry registry = new AgentToolRegistry(providers, memory, CircuitBreakerRegistry.ofDefaults(),
                policy(Map.of()));
        registry.setMcpSyncFallback(clientsProvider, null, null, converterProvider);

        assertThat(registry.callbacks()).extracting(callback -> callback.getToolDefinition().name())
                .contains("kex_list_topics");
    }

    /**
     * Le défaut : le provider de Spring AI ouvrait lui-même les connexions fermées, une par une, et chaque
     * message du chat attendait deux fois le délai d'initialisation d'un serveur muet.
     */
    @Test
    @SuppressWarnings("unchecked")
    void une_connexion_absente_n_est_pas_interrogee_et_les_autres_gardent_leurs_outils() {
        SyncMcpToolCallbackProvider group = mock(SyncMcpToolCallbackProvider.class);
        ObjectProvider<ToolCallbackProvider> providers = mock(ObjectProvider.class);
        when(providers.orderedStream()).thenAnswer(ignored -> Stream.of(group));
        ObjectProvider<MemoryTools> memory = mock(ObjectProvider.class);
        when(memory.stream()).thenAnswer(ignored -> Stream.empty());

        McpSyncClient mute = mock(McpSyncClient.class);
        when(mute.getClientInfo()).thenReturn(new McpSchema.Implementation("kex-agent - muet", "1.0"));
        McpSyncClient healthy = mock(McpSyncClient.class);
        when(healthy.getClientInfo()).thenReturn(new McpSchema.Implementation("kex-agent - kafka-explorer", "1.0"));
        when(healthy.getClientCapabilities()).thenReturn(McpSchema.ClientCapabilities.builder().build());
        McpSchema.Tool topics = McpSchema.Tool.builder().name("kex_list_topics").description("List topics")
                .inputSchema(Map.of("type", "object")).build();
        when(healthy.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(topics), null));
        ObjectProvider<List<McpSyncClient>> clients = mock(ObjectProvider.class);
        when(clients.getIfAvailable(any())).thenReturn(List.of(mute, healthy));

        com.kex.agent.mcp.McpToolCatalog catalog = mock(com.kex.agent.mcp.McpToolCatalog.class);
        when(catalog.isReady("kafka-explorer")).thenReturn(true);
        ObjectProvider<com.kex.agent.mcp.McpToolCatalog> catalogs = mock(ObjectProvider.class);
        when(catalogs.getIfAvailable()).thenReturn(catalog);

        AgentToolRegistry registry = new AgentToolRegistry(providers, memory, CircuitBreakerRegistry.ofDefaults(),
                policy(Map.of()));
        registry.setMcpSyncFallback(clients, null, null, null);
        registry.setCatalog(catalogs);

        assertThat(registry.callbacks()).extracting(callback -> callback.getToolDefinition().name())
                .containsExactly("kex_list_topics");
        verify(catalog).initializePending();
        verify(catalog).discoverySucceeded("kafka-explorer");
        verify(mute, org.mockito.Mockito.never()).listTools();
        verify(group, org.mockito.Mockito.never()).getToolCallbacks();

        // Un listing refusé sur une connexion ouverte est une panne au même titre, et laisse sa cause.
        RuntimeException refused = new IllegalStateException("tools/list refusé");
        when(healthy.listTools()).thenThrow(refused);
        assertThat(registry.callbacks()).isEmpty();
        verify(catalog).discoveryFailed("kafka-explorer", refused);
    }

    private ToolInvocationPolicy policy(Map<String, ToolControlProperties.Rule> rules) {
        return new ToolInvocationPolicy(new ToolControlProperties(false, 12, 256, 1000, rules, List.of()), new ObjectMapper());
    }
}
