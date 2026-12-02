// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp.server;

import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Le client 2026-07-28 du SDK MCP officiel (paquet {@code io.modelcontextprotocol.modern}, SDK 2.2.0)
 * contre le serveur MCP de Kex démarré sur un vrai port, chaîne de sécurité comprise. Un test écrit
 * d'après la lecture de la spécification vérifie ce lecteur ; celui-ci vérifie qu'une autre
 * implémentation, celle de référence pour Java, est d'accord.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"kex.agent.api-key=secret", "kex.agent.rate-limit.enabled=false", "kex.mcp.server.enabled=true"})
@ActiveProfiles("test")
class KexMcpServerSdkModernInteropTest {

    @LocalServerPort
    int port;

    private McpSyncClient client() {
        HttpClientMcpTransport transport = HttpClientMcpTransport
                .builder("http://localhost:" + port + "/api/agent/mcp-server")
                .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers, context) ->
                        headers.set("Authorization", "Bearer secret")))
                .build();
        return McpClient.sync(transport).build();
    }

    @Test
    void le_client_moderne_du_sdk_decouvre_liste_appelle_et_lit() {
        McpSyncClient client = client();

        McpSchema.DiscoverResult discovered = client.discover();
        assertThat(discovered.supportedVersions()).startsWith("2026-07-28").contains("2025-11-25");
        assertThat(discovered.ttlMs()).isEqualTo(3_600_000L);

        var tools = client.tools().list();
        assertThat(tools.tools()).extracting(McpSchema.Tool::name).contains("harness_status", "harness_diagnose_topic");

        McpSchema.CallToolResult status = client.tool("harness_status").call();
        assertThat(status.content()).isNotEmpty();

        var prompts = client.prompts().list();
        assertThat(prompts.prompts()).extracting(McpSchema.Prompt::name).containsExactly("harness_supervision_triage");

        var resources = client.resources().list();
        assertThat(resources.resources()).isNotEmpty();
    }
}
