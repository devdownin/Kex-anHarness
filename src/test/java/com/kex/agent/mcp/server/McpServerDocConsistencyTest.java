// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Vérifie que chaque outil, ressource et prompt du serveur MCP est documenté dans docs/MCP.md. */
class McpServerDocConsistencyTest {

    private static final Pattern TOOL_NAME = Pattern.compile("McpServerCatalog\\.tool(?:WithInput)?\\(\"([^\"]+)\"");
    private static final Pattern RESOURCE_URI = Pattern.compile("McpServerCatalog\\.resource\\(\"([^\"]+)\"");
    private static final Pattern TEMPLATE_URI = Pattern.compile("\"uriTemplate\",\\s*\"([^\"]+)\"");
    private static final Pattern PROMPT_NAME = Pattern.compile("Map\\.of\\(\"name\",\\s*\"(harness_[^\"]+)\"");

    @Test
    void chaque_primitive_du_serveur_mcp_est_documentee_dans_docs_mcp() throws IOException {
        String controller = Files.readString(Path.of("src/main/java/com/kex/agent/mcp/server/KexMcpServerController.java"));
        String doc = Files.readString(Path.of("docs/MCP.md"));

        List<String> tools = extract(TOOL_NAME, controller);
        List<String> resources = extract(RESOURCE_URI, controller);
        List<String> templates = extract(TEMPLATE_URI, controller);
        List<String> prompts = extract(PROMPT_NAME, controller);

        assertThat(tools).isNotEmpty();
        assertThat(resources).isNotEmpty();
        assertThat(templates).isNotEmpty();
        assertThat(prompts).isNotEmpty();

        for (String tool : tools) {
            assertThat(doc).as("outil MCP documenté : %s", tool).contains("`" + tool + "`");
        }
        for (String uri : resources) {
            assertThat(doc).as("ressource MCP documentée : %s", uri).contains("`" + uri + "`");
        }
        for (String uriTemplate : templates) {
            assertThat(doc).as("modèle de ressource MCP documenté : %s", uriTemplate).contains("`" + uriTemplate + "`");
        }
        for (String prompt : prompts) {
            assertThat(doc).as("prompt MCP documenté : %s", prompt).contains("`" + prompt + "`");
        }
    }

    private static List<String> extract(Pattern pattern, String source) {
        Matcher matcher = pattern.matcher(source);
        return matcher.results().map(result -> result.group(1)).distinct().toList();
    }
}
