// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * Ce que le catalogue demande à un serveur MCP, quelle que soit l'époque du protocole.
 *
 * <p>Les noms et les types sont ceux du client 2025 ({@link McpSyncClient}), et ce n'est pas une
 * paresse : le catalogue, les vues Kafka, la supervision et les tâches les lisent depuis toujours,
 * et une connexion 2026-07-28 doit leur rendre la même chose. {@link #legacy} délègue tel quel ;
 * {@link ModernCatalogClient} parle 2026-07-28 et convertit à la frontière, en un seul endroit.
 */
public interface McpCatalogClient {

    boolean isInitialized();

    McpSchema.InitializeResult initialize();

    McpSchema.InitializeResult getCurrentInitializationResult();

    McpSchema.Implementation getServerInfo();

    McpSchema.Implementation getClientInfo();

    McpSchema.ServerCapabilities getServerCapabilities();

    McpSchema.ListToolsResult listTools();

    McpSchema.ListToolsResult listTools(String cursor);

    McpSchema.CallToolResult callTool(McpSchema.CallToolRequest request);

    McpSchema.ListResourcesResult listResources();

    McpSchema.ListResourcesResult listResources(String cursor);

    McpSchema.ListResourceTemplatesResult listResourceTemplates(String cursor);

    McpSchema.ListPromptsResult listPrompts();

    McpSchema.ListPromptsResult listPrompts(String cursor);

    McpSchema.GetPromptResult getPrompt(McpSchema.GetPromptRequest request);

    McpSchema.ReadResourceResult readResource(McpSchema.ReadResourceRequest request);

    void close();

    static McpCatalogClient legacy(McpSyncClient client) {
        return new LegacyCatalogClient(client);
    }

    /** Le client 2025, sans rien changer : chaque méthode délègue à son homonyme. */
    record LegacyCatalogClient(McpSyncClient client) implements McpCatalogClient {
        @Override public boolean isInitialized() { return client.isInitialized(); }
        @Override public McpSchema.InitializeResult initialize() { return client.initialize(); }
        @Override public McpSchema.InitializeResult getCurrentInitializationResult() { return client.getCurrentInitializationResult(); }
        @Override public McpSchema.Implementation getServerInfo() { return client.getServerInfo(); }
        @Override public McpSchema.Implementation getClientInfo() { return client.getClientInfo(); }
        @Override public McpSchema.ServerCapabilities getServerCapabilities() { return client.getServerCapabilities(); }
        @Override public McpSchema.ListToolsResult listTools() { return client.listTools(); }
        @Override public McpSchema.ListToolsResult listTools(String cursor) { return client.listTools(cursor); }
        @Override public McpSchema.CallToolResult callTool(McpSchema.CallToolRequest request) { return client.callTool(request); }
        @Override public McpSchema.ListResourcesResult listResources() { return client.listResources(); }
        @Override public McpSchema.ListResourcesResult listResources(String cursor) { return client.listResources(cursor); }
        @Override public McpSchema.ListResourceTemplatesResult listResourceTemplates(String cursor) { return client.listResourceTemplates(cursor); }
        @Override public McpSchema.ListPromptsResult listPrompts() { return client.listPrompts(); }
        @Override public McpSchema.ListPromptsResult listPrompts(String cursor) { return client.listPrompts(cursor); }
        @Override public McpSchema.GetPromptResult getPrompt(McpSchema.GetPromptRequest request) { return client.getPrompt(request); }
        @Override public McpSchema.ReadResourceResult readResource(McpSchema.ReadResourceRequest request) { return client.readResource(request); }
        @Override public void close() { client.close(); }
    }
}
