// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.Arrays;
import java.util.Map;

import com.kex.agent.config.AgentToolRegistry;
import com.kex.agent.tools.ToolInvocationPolicy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Kex face à un serveur qui ne parle que MCP 2026-07-28, connexion déclarée {@code protocol: MODERN}.
 *
 * <p>Ce qui doit rester vrai quand une connexion change d'époque : le catalogue la voit et l'appelle
 * (supervision, vues Kafka, tâches passent par lui), le modèle reçoit ses outils sous <em>le même
 * nom</em> qu'en 2025 — les règles, les tâches et les compétences y sont écrites — rattachés à leur
 * connexion pour le disjoncteur, le jeton part par la même règle d'origine, et un outil que le
 * serveur déclare mutant n'est pas pris pour une lecture.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
class ModernMcpConnectionIntegrationTest {

    private static final ModernFakeMcpServer SERVER = start();

    private static ModernFakeMcpServer start() {
        try {
            return new ModernFakeMcpServer();
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String url = "http://127.0.0.1:" + SERVER.port();
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.url", () -> url);
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.endpoint", () -> "/mcp");
        registry.add("spring.ai.mcp.client.streamable-http.connections.kafka-explorer.protocol", () -> "MODERN");
        registry.add("kex.mcp.bearer-tokens[0].url-prefix", () -> url);
        registry.add("kex.mcp.bearer-tokens[0].token", () -> ModernFakeMcpServer.TOKEN);
        registry.add("kex.agent.tools.rules.kafka-explorer__kex_list_topics.read-only", () -> "true");
        registry.add("kex.agent.tools.rules.kafka-explorer__kex_reset_offsets.read-only", () -> "true");
    }

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @Autowired
    McpToolCatalog catalog;

    @Autowired
    AgentToolRegistry registry;

    @Autowired
    ConnectionTrackingToolNames names;

    @Autowired
    ToolInvocationPolicy policy;

    @Test
    void le_catalogue_voit_la_connexion_2026_et_l_appelle_avec_le_jeton() {
        McpServerInfo info = catalog.servers().stream()
                .filter(server -> "kafka-explorer".equals(server.connection())).findFirst().orElseThrow();
        assertThat(info.protocolVersion()).isEqualTo("2026-07-28");
        assertThat(info.serverName()).isEqualTo("modern-fake");

        int before = SERVER.calls.get();
        McpToolResult result = catalog.call("kafka-explorer", "kex_list_topics", Map.of());

        assertThat(result.error()).isFalse();
        assertThat(result.structuredContent()).isEqualTo(Map.of("topics", java.util.List.of("orders", "payments")));
        assertThat(SERVER.calls.get()).isEqualTo(before + 1);
    }

    @Test
    void le_modele_recoit_les_outils_sous_leur_nom_2025_rattaches_a_la_connexion() {
        var tools = Arrays.stream(registry.callbacks()).map(ToolCallback::getToolDefinition)
                .map(definition -> definition.name()).toList();

        // `kex_reset_offsets` se déclare destructeur et aucune règle ne le classe : le modèle ne le voit pas.
        assertThat(tools).contains("kex_list_topics").doesNotContain("kex_reset_offsets");
        assertThat(names.connectionOf("kex_list_topics")).contains("kafka-explorer");
    }

    @Test
    void un_outil_declare_mutant_par_le_serveur_2026_n_est_pas_une_lecture() {
        catalog.discoverTools("kafka-explorer");
        assertThat(catalog.isReadOnly("kafka-explorer", "kex_list_topics")).isTrue();
        assertThat(catalog.isReadOnly("kafka-explorer", "kex_reset_offsets")).isFalse();
    }

    @Test
    void une_extension_declaree_par_server_discover_est_vue_et_une_connexion_2025_n_en_a_pas() {
        assertThat(catalog.declaresExtension("kafka-explorer", McpSkillsExtensionClient.EXTENSION)).isTrue();
        assertThat(catalog.declaresExtension("kafka-explorer", "io.example/absente")).isFalse();
    }

    @Autowired
    io.micrometer.tracing.Tracer tracer;

    @Test
    void un_serveur_ajoute_a_chaud_en_modern_est_joint_avec_son_jeton_et_declare_l_extension() {
        var info = catalog.register(new McpServerRegistration("ajoute", "HTTP", "http://127.0.0.1:" + SERVER.port(), "/mcp",
                ModernFakeMcpServer.TOKEN, Map.of(), null, java.util.List.of(), Map.of(), true, java.util.Set.of(),
                Map.of(), "MODERN"));
        try {
            assertThat(info.protocolVersion()).isEqualTo("2026-07-28");
            assertThat(info.serverName()).isEqualTo("modern-fake");
            assertThat(catalog.call("ajoute", "kex_list_topics", Map.of()).error()).isFalse();
            assertThat(catalog.declaresExtension("ajoute", McpSkillsExtensionClient.EXTENSION)).isTrue();
            assertThat(catalog.registration("ajoute")).get().extracting(McpServerRegistration::protocol).isEqualTo("MODERN");
            // Son URL et son jeton sont ceux de l'enregistrement : c'est ce qu'importer ses compétences utilisera.
            var target = catalog.skillsTarget("ajoute");
            assertThat(target).get().satisfies(found -> {
                assertThat(found.endpoint().toString()).isEqualTo("http://127.0.0.1:" + SERVER.port() + "/mcp");
                assertThat(found.headers()).containsEntry("Authorization", "Bearer " + ModernFakeMcpServer.TOKEN);
            });
        }
        finally {
            catalog.unregister("ajoute");
        }
    }

    @Test
    void le_contexte_de_trace_courant_part_vers_le_serveur_2026() {
        var span = tracer.nextSpan().name("appel-modern").start();
        try (var ignored = tracer.withSpan(span)) {
            catalog.call("kafka-explorer", "kex_list_topics", Map.of());
        }
        finally {
            span.end();
        }

        assertThat(SERVER.traceparents).isNotEmpty();
    }
}
