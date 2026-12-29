// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.ToolCallRecorder;
import com.kex.agent.config.AgentToolRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Sinks;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L'avancement d'un outil, du serveur au flux du chat, sur les quatre chemins : une connexion déclarée ou
 * ajoutée à chaud, en 2025 comme en 2026-07-28. Chacun porte le jeton à sa façon ; aucun simulacre ici,
 * car c'est précisément le jeton envoyé sur le réseau qui décide si le serveur parle.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
class ToolProgressIntegrationTest {

    private static final String LEGACY_TOOLS = """
            {"tools":[{"name":"run_audit","inputSchema":{"type":"object"}}]}""";
    private static final FakeMcpServer LEGACY = legacy();
    private static final ModernFakeMcpServer MODERN = modern();

    private static FakeMcpServer legacy() {
        try {
            return new FakeMcpServer().withToolsList(LEGACY_TOOLS).withProgress("run_audit", "Analyse des dépendances");
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ModernFakeMcpServer modern() {
        try {
            ModernFakeMcpServer server = new ModernFakeMcpServer();
            server.addProgressTool("run_modern_audit", "Analyse des dépendances");
            return server;
        }
        catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String legacy = "http://127.0.0.1:" + LEGACY.port();
        String modern = "http://127.0.0.1:" + MODERN.port();
        registry.add("spring.ai.mcp.client.streamable-http.connections.faux.url", () -> legacy);
        registry.add("spring.ai.mcp.client.streamable-http.connections.faux.endpoint", () -> "/mcp");
        registry.add("spring.ai.mcp.client.streamable-http.connections.moderne.url", () -> modern);
        registry.add("spring.ai.mcp.client.streamable-http.connections.moderne.endpoint", () -> "/mcp");
        registry.add("spring.ai.mcp.client.streamable-http.connections.moderne.protocol", () -> "MODERN");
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

    private List<AgentEvent> events(String tool) {
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        var callback = Arrays.stream(registry.callbacks())
                .filter(candidate -> candidate.getToolDefinition().name().equals(tool)).findFirst().orElseThrow();
        String result = callback.call("{}", new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, new ToolCallRecorder(sink))));
        assertThat(result).containsAnyOf("pong", "ok");
        sink.tryEmitComplete();
        return sink.asFlux().collectList().block();
    }

    private void assertProgress(String tool) {
        assertThat(events(tool)).satisfiesExactly(
                start -> assertThat(start).isEqualTo(new AgentEvent.ToolStart(tool)),
                step -> assertThat(step).isEqualTo(new AgentEvent.ToolProgress(tool, 3, 12d, "Analyse des dépendances")),
                end -> assertThat(end).isInstanceOf(AgentEvent.ToolCall.class));
    }

    @Test
    void une_connexion_declaree_2025_relaie_l_avancement() {
        assertProgress("run_audit");
    }

    @Test
    void une_connexion_declaree_2026_relaie_l_avancement() {
        assertProgress("run_modern_audit");
    }

    @Test
    void un_serveur_ajoute_dans_la_console_relaie_l_avancement_dans_les_deux_protocoles() {
        catalog.register(new McpServerRegistration("ajoute", "HTTP", "http://127.0.0.1:" + LEGACY.port(), "/mcp",
                FakeMcpServer.TOKEN, Map.of(), null, List.of(), Map.of(), true, Set.of(), Map.of()));
        catalog.register(new McpServerRegistration("recent", "HTTP", "http://127.0.0.1:" + MODERN.port(), "/mcp",
                ModernFakeMcpServer.TOKEN, Map.of(), null, List.of(), Map.of(), true, Set.of(), Map.of(), "MODERN"));
        try {
            assertProgress("ajoute__run_audit");
            assertProgress("recent__run_modern_audit");
        }
        finally {
            catalog.unregister("ajoute");
            catalog.unregister("recent");
        }
    }
}
