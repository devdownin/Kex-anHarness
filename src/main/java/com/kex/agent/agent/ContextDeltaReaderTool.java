// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * {@code read_delivered_context}, construit pour une seule demande lorsque la déduplication de
 * session ({@code --delta}) remplace des éléments déjà fournis aux tours précédents par une
 * référence compacte.
 *
 * <p>Même frontière que {@link SkillReaderTool} : ne lit que la carte bornée préparée pour ce tour,
 * sans accès aux dépôts ni à d'autres locataires.
 */
public final class ContextDeltaReaderTool implements ToolCallback {
    public static final String NAME = "read_delivered_context";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ToolDefinition DEFINITION = new DefaultToolDefinition(NAME,
            "Relit le texte intégral d'un élément de contexte (charte, résumé, compétence invariante ou "
                    + "document de référence) déjà fourni lors d'un tour précédent et référencé en mode delta.",
            """
            {"type":"object","properties":{"id":{"type":"string","description":"Clé listée dans la référence delta (ex. charter, summary:<id>, skill:<id>, source:<id>)"}},"required":["id"]}""");

    private final Map<String, String> items;

    public ContextDeltaReaderTool(Map<String, String> items) {
        this.items = Map.copyOf(items);
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return DEFINITION;
    }

    @Override
    public String call(String input) {
        return call(input, null);
    }

    @Override
    public String call(String input, ToolContext toolContext) {
        AgentExecution.ensureActive(toolContext);
        return ToolCallRecorder.timed(toolContext, NAME, () -> read(id(input)));
    }

    private String read(String id) {
        String body = id == null ? null : items.get(id);
        if (body == null) return "Aucun élément de contexte « " + id + " » référencé en mode delta pour ce tour.";
        return body;
    }

    private static String id(String input) {
        try {
            JsonNode id = JSON.readTree(input == null ? "{}" : input).get("id");
            return id == null || !id.isTextual() ? null : id.asText().strip();
        }
        catch (Exception ex) {
            return null;
        }
    }
}
