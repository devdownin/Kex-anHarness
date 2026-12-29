// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Les lectures communes aux présentateurs : l'enveloppe {@code ToolResult} d'Explorer (mesures,
 * couverture, avertissements) se lit de la même façon quel que soit l'outil. Une seule copie, pour
 * qu'une mesure absente ne devienne pas zéro dans une vue et « non mesurée » dans l'autre.
 */
final class ToolResultFields {

    private static final List<String> COVERAGE_FIELDS = List.of("topicsRequested", "topicsScanned",
            "topicsNotReached", "recordsScanned", "elapsedMs", "stopReason", "windowStart", "windowEnd");

    private ToolResultFields() { }

    /**
     * Une mesure telle que l'outil l'a rendue. Un nombre nu est accepté comme mesuré (une version
     * antérieure du contrat) ; tout le reste — champ absent, {@code null}, objet sans statut — est
     * non mesuré, avec une raison qui dit que la valeur manquait.
     */
    static Map<String, Object> measured(JsonNode node) {
        if (node != null && node.isNumber()) {
            return Map.of("measured", true, "value", node.numberValue());
        }
        if (node != null && node.isObject() && node.path("measured").isBoolean()) {
            JsonNode value = node.get("value");
            if (node.get("measured").booleanValue() && value != null && value.isNumber()) {
                return Map.of("measured", true, "value", value.numberValue());
            }
            if (!node.get("measured").booleanValue()) {
                String reason = node.path("reason").isTextual() && !node.get("reason").textValue().isBlank()
                        ? node.get("reason").textValue() : "raison non donnée par l'outil";
                return Map.of("measured", false, "reason", reason);
            }
        }
        return Map.of("measured", false, "reason", "absent du résultat de l'outil");
    }

    /**
     * Une date ISO-8601, nue ou dans une mesure, rendue en millisecondes : la console n'affiche une date
     * qu'à partir d'un nombre. Un texte qui n'est pas une date est non mesuré, jamais recopié.
     */
    static Map<String, Object> instant(JsonNode node) {
        JsonNode value = node != null && node.isObject() && node.path("measured").asBoolean(false) ? node.get("value") : node;
        if (value == null || !value.isTextual()) return measured(node);
        try {
            return Map.of("measured", true, "value", java.time.Instant.parse(value.textValue()).toEpochMilli());
        }
        catch (java.time.format.DateTimeParseException e) {
            return Map.of("measured", false, "reason", "date illisible dans le résultat de l'outil");
        }
    }

    /**
     * Les champs d'Explorer recopiés, plus les deux que la console lit ({@code complete},
     * {@code notReached}). Complet se décide comme Explorer le décide ({@code Coverage.complete()},
     * non sérialisé) : sur {@code EXHAUSTED}, et rien d'autre — avec en plus aucune source non lue.
     */
    static Map<String, Object> coverage(JsonNode node) {
        if (node == null || !node.isObject()) return null;
        Map<String, Object> coverage = new LinkedHashMap<>();
        List<String> notReached = new ArrayList<>();
        node.path("topicsNotReached").forEach(name -> { if (name.isTextual()) notReached.add(name.textValue()); });
        coverage.put("complete", "EXHAUSTED".equals(text(node, "stopReason")) && notReached.isEmpty());
        coverage.put("notReached", notReached);
        for (String field : COVERAGE_FIELDS) {
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) continue;
            if (value.isNumber()) coverage.put(field, value.numberValue());
            else if (value.isTextual()) coverage.put(field, value.textValue());
            else if (value.isArray()) {
                List<String> names = new ArrayList<>();
                value.forEach(name -> { if (name.isTextual()) names.add(name.textValue()); });
                coverage.put(field, names);
            }
        }
        return coverage;
    }

    static List<Map<String, Object>> warnings(JsonNode node) {
        List<Map<String, Object>> warnings = new ArrayList<>();
        if (node == null || !node.isArray()) return warnings;
        node.forEach(warning -> {
            String message = text(warning, "message");
            if (message == null) return;
            Map<String, Object> copy = new LinkedHashMap<>();
            copy.put("severity", textOr(warning, "severity", "INFO"));
            copy.put("code", text(warning, "code"));
            copy.put("message", message);
            warnings.add(copy);
        });
        return warnings;
    }

    static String hidden(long count, String one, String many, boolean feminine, String property) {
        return count <= 0 ? "" : count + " " + (count > 1 ? many : one) + " non affiché" + (feminine ? "e" : "")
                + (count > 1 ? "s" : "") + " (plafond " + property + ")";
    }

    static Number number(JsonNode node) {
        return node != null && node.isNumber() ? node.numberValue() : null;
    }

    static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }

    static String textOr(JsonNode node, String field, String fallback) {
        String value = text(node, field);
        return value == null ? fallback : value;
    }
}
