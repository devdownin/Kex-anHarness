// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.Arrays;
import java.util.List;

import com.kex.agent.config.AgentToolRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rafraîchir une connexion déclarée doit atteindre le modèle, pas seulement l'écran : ses outils
 * passent par le cache de Spring AI, que le catalogue de la console ne lit pas. Les deux connexions
 * livrées sont jointes ici, une par époque du protocole : avec une seule absente, la collecte isolée
 * n'a pas de cache et le test ne prouverait rien.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
class McpDeclaredRefreshIntegrationTest {

    private static final FakeMcpServer LEGACY;
    private static final ModernFakeMcpServer MODERN;

    static {
        try {
            LEGACY = new FakeMcpServer();
            MODERN = new ModernFakeMcpServer();
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String legacy = "http://127.0.0.1:" + LEGACY.port();
        String modern = "http://127.0.0.1:" + MODERN.port();
        registry.add("spring.ai.mcp.client.streamable-http.connections.myarchitec.url", () -> legacy);
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.url", () -> modern);
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.protocol", () -> "MODERN");
        registry.add("kex.mcp.bearer-tokens[0].url-prefix", () -> legacy);
        registry.add("kex.mcp.bearer-tokens[0].token", () -> FakeMcpServer.TOKEN);
        registry.add("kex.mcp.bearer-tokens[1].url-prefix", () -> modern);
        registry.add("kex.mcp.bearer-tokens[1].token", () -> ModernFakeMcpServer.TOKEN);
    }

    @AfterAll
    static void stop() {
        LEGACY.close();
        MODERN.close();
    }

    @Autowired
    McpToolCatalog catalog;

    @Autowired
    AgentToolRegistry registry;

    @Test
    void le_modele_recoit_les_nouveaux_outils_apres_un_rafraichissement() {
        assertThat(offered()).contains("echo", "kex_list_topics");
        catalog.servers();

        LEGACY.withToolsList("""
                {"tools":[{"name":"echo","inputSchema":{"type":"object"}},
                          {"name":"nouvel_audit","inputSchema":{"type":"object"}}]}""");
        MODERN.addTool("kex_nouvel_outil");
        assertThat(offered()).as("le cache de Spring AI tient en 2025").doesNotContain("nouvel_audit");

        assertThat(catalog.refresh("myarchitec").toolDiff().added()).containsExactly("nouvel_audit");
        assertThat(offered()).contains("nouvel_audit");
        assertThat(catalog.refresh("kafka-explorer").toolDiff().added()).containsExactly("kex_nouvel_outil");
        assertThat(offered()).contains("kex_nouvel_outil");
    }

    private List<String> offered() {
        return Arrays.stream(registry.callbacks()).map(tool -> tool.getToolDefinition().name()).toList();
    }
}
