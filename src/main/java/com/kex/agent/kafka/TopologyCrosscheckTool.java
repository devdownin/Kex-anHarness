// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentExecution;
import com.kex.agent.agent.ToolCallRecorder;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * {@code kafka_topology_crosscheck} : croise les topics que le code d'un dépôt nomme avec ceux du
 * cluster. Lecture seule des deux côtés ; le croisement est fait en code
 * ({@link TopologyCrosscheckService}), le modèle ne fournit que le dépôt.
 */
public final class TopologyCrosscheckTool implements ToolCallback {

    public static final String NAME = "kafka_topology_crosscheck";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ToolDefinition DEFINITION = new DefaultToolDefinition(NAME,
            "Croise les topics Kafka que le code d'un dépôt déclare (relevés par Argos Architect) avec ceux que le "
                    + "cluster contient (Argos Explorer) : déclarés et présents, déclarés mais non retrouvés, "
                    + "présents mais non retrouvés dans le code. Puis, service par service : consommateur du code dont le "
                    + "groupe n'est pas vu, groupe vu qu'aucun code ne déclare, topic produit mais vide. "
                    + "Chaque service porte son composant (componentId, lu dans catalog-info.yaml, null s'il n'est "
                    + "pas déclaré : ne jamais le déduire du nom du service). "
                    + "Dit ce qu'il n'a pas pu résoudre. Lecture seule, sauf audit_output_dir : l'écart est alors versé "
                    + "à cet audit Argos Architect en constats candidats, avec la fiche de revue humaine.",
            "{\"type\":\"object\",\"properties\":{"
                    + "\"source_path\":{\"type\":\"string\",\"description\":\"Dépôt à lire, tel qu’Argos Architect le voit (ex. /target)\"},"
                    + "\"ref\":{\"type\":\"string\",\"description\":\"Branche, tag ou commit ; absent : l'état courant\"},"
                    + "\"audit_output_dir\":{\"type\":\"string\",\"description\":\"Dossier d'un audit Argos Architect (bootstrap_audit) "
                    + "où verser les écarts ; absent : rien n'est écrit\"}},"
                    + "\"required\":[\"source_path\"]}");

    private final TopologyCrosscheckService service;

    public TopologyCrosscheckTool(TopologyCrosscheckService service) {
        this.service = service;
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
        JsonNode arguments;
        try {
            arguments = JSON.readTree(input == null || input.isBlank() ? "{}" : input);
        }
        catch (JsonProcessingException ex) {
            arguments = JSON.createObjectNode();
        }
        String source = arguments.path("source_path").asText(null);
        String ref = arguments.path("ref").asText(null);
        String audit = arguments.path("audit_output_dir").asText(null);
        return ToolCallRecorder.timed(toolContext, NAME, null, () -> {
            Map<String, Object> result = service.crosscheck(source, ref);
            if (audit == null || audit.isBlank()) return write(result);
            Map<String, Object> withAudit = new LinkedHashMap<>(result);
            withAudit.put("audit", service.importIntoAudit(result, source, audit));
            return write(withAudit);
        });
    }

    private static String write(Map<String, Object> result) {
        try {
            return JSON.writeValueAsString(result);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Croisement non sérialisable", ex);
        }
    }
}
