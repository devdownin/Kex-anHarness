// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.Coverage;

/**
 * Ce qu'un résultat d'outil dit de sa propre fiabilité (§5.5) : jusqu'où il a lu ({@code coverage})
 * et si ses mesures ont abouti ({@code measured}). Lu sur le résultat brut, avant l'extrait masqué :
 * ni l'un ni l'autre n'est une donnée sensible, et l'extrait peut manquer (résultat trop long, texte
 * libre) alors que ces deux signaux restent lisibles.
 *
 * @param stopReason motif d'arrêt du relevé, {@code null} quand le résultat ne porte pas d'enveloppe
 * @param measured {@code false} dès qu'une mesure du résultat a échoué ; {@code true} si toutes celles
 *                 qu'il déclare ont abouti ; {@code null} s'il n'en déclare aucune
 */
public record ToolResultSignals(String stopReason, Boolean measured) {

    public static final ToolResultSignals NONE = new ToolResultSignals(null, null);
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Au-delà, on ne parcourt pas : le coût d'un signal ne doit pas dépasser celui de l'appel. */
    private static final int MAX_CHARACTERS = 1_000_000;
    private static final int MAX_DEPTH = 16;

    static ToolResultSignals from(Object result) {
        if (!(result instanceof String text) || text.isBlank() || text.length() > MAX_CHARACTERS) return NONE;
        JsonNode root;
        try {
            root = JSON.readTree(text);
        }
        catch (Exception ex) {
            return NONE;
        }
        if (root == null || !root.isContainerNode()) return NONE;
        JsonNode envelope = root.path("coverage");
        String stop = envelope.isObject()
                ? Coverage.from(JSON.convertValue(envelope, java.util.Map.class)).stopReason().name() : null;
        int[] counts = new int[2];
        measured(root, 0, counts);
        Boolean measured = counts[0] > 0 ? Boolean.FALSE : counts[1] > 0 ? Boolean.TRUE : null;
        return new ToolResultSignals(stop, measured);
    }

    /** Compte les {@code "measured": false} ({@code counts[0]}) et {@code true} ({@code counts[1]}). */
    private static void measured(JsonNode node, int depth, int[] counts) {
        if (depth > MAX_DEPTH) return;
        if (node.isObject()) {
            JsonNode flag = node.get("measured");
            if (flag != null && flag.isBoolean()) counts[flag.booleanValue() ? 1 : 0]++;
            node.forEach(child -> measured(child, depth + 1, counts));
        }
        else if (node.isArray()) {
            node.forEach(child -> measured(child, depth + 1, counts));
        }
    }
}
