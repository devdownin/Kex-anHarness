// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;

/**
 * Appelle la simulation d'une action et fige ce qu'elle a rendu ({@link ActionSimulation}). Sans LLM :
 * les valeurs viennent de la réponse structurée de l'outil, désignées par les pointeurs de
 * l'exploitant, jamais d'un texte que le modèle aurait écrit.
 */
final class ActionSimulator {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_SHOWN_CHARS = 256;

    /** L'un des deux est renseigné : une simulation figée, ou le motif pour lequel il n'y en a pas. */
    record Outcome(Simulation simulation, String failure) {
    }

    private ActionSimulator() {
    }

    /**
     * Mêmes arguments que l'appel réel — proposés par le modèle, puis fixes, puis identité de la
     * décision — à ceci près que ceux de la simulation l'emportent sur tous : c'est ce qui garantit
     * qu'aucun argument proposé ne peut retirer un {@code dryRun: true}.
     */
    static Outcome simulate(Decision decision, ActionBinding binding, Instant at, McpToolCatalog tools) {
        ActionSimulation simulation = binding.simulation();
        Map<String, Object> sent = new TreeMap<>(decision.actionArguments());
        sent.putAll(binding.arguments());
        sent.putAll(simulation.arguments());
        Map<String, Object> arguments = new HashMap<>(sent);
        arguments.put("processId", decision.processId());
        arguments.put("decisionId", decision.id());
        McpToolResult result;
        try {
            result = tools.callGoverned(binding.connection(), binding.tool(), arguments);
        }
        catch (RuntimeException ex) {
            return failed("appel en échec (" + ex.getClass().getSimpleName() + ")");
        }
        if (result == null || result.error()) {
            String detail = result == null ? "" : String.join(" ", result.content());
            return failed(detail.isBlank() ? "l'outil a refusé la simulation" : bounded(detail));
        }
        if (result.structuredContent() == null) {
            return failed("réponse structurée absente : rien de vérifiable à présenter");
        }
        JsonNode evidence = JSON.valueToTree(result.structuredContent());
        Map<String, Object> carried = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : new TreeMap<>(simulation.carry()).entrySet()) {
            JsonNode value = evidence.at(JsonPointer.compile(entry.getValue()));
            if (!value.isValueNode() || value.isNull()) {
                return failed("la simulation n'a pas rendu " + entry.getValue());
            }
            carried.put(entry.getKey(), scalar(value));
        }
        Map<String, Object> shown = new LinkedHashMap<>();
        simulation.show().forEach((label, pointer) -> shown.put(label, displayed(evidence.at(JsonPointer.compile(pointer)))));
        return new Outcome(new Simulation(at, sent, carried, shown), null);
    }

    private static Outcome failed(String reason) {
        return new Outcome(null, "Simulation en échec, rien n'a été écrit ni ne peut être approuvé : " + reason);
    }

    private static Object scalar(JsonNode value) {
        if (value.isBoolean()) return value.booleanValue();
        if (value.isIntegralNumber()) return value.longValue();
        if (value.isNumber()) return value.decimalValue();
        return value.asText();
    }

    /**
     * Une valeur mesurée de l'Explorer ({@code {value, measured, reason}}) s'affiche par sa valeur ou
     * par son motif : « non mesuré » ne doit jamais se lire comme un nombre.
     */
    private static Object displayed(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) return "absent";
        if (value.isObject() && value.has("measured")) {
            return value.path("measured").asBoolean(false) && value.has("value")
                    ? displayed(value.get("value"))
                    : "non mesuré : " + bounded(value.path("reason").asText("motif absent"));
        }
        return value.isValueNode() ? scalar(value) : bounded(value.toString());
    }

    private static String bounded(String value) {
        return value.length() > MAX_SHOWN_CHARS ? value.substring(0, MAX_SHOWN_CHARS) + "…" : value;
    }
}
