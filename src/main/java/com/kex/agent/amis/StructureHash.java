// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Calcule une signature structurelle déterministe ({@code structure_hash}, §7.3) à partir de
 * l'arbre des chemins de clés et des types JSON, <strong>sans aucune valeur</strong>. Les tableaux
 * normalisent leurs types d'éléments en ignorant leur cardinalité afin que deux lots de tailles
 * différentes issus du même outil produisent exactement le même {@code structure_hash}.
 */
public final class StructureHash {

    private StructureHash() {}

    public static String compute(JsonNode root) {
        if (root == null) {
            return AmisSecretStore.sha256Hex("null");
        }
        String descriptor = describe(root);
        return AmisSecretStore.sha256Hex(descriptor);
    }

    static String describe(JsonNode node) {
        if (node == null || node.isNull()) return "null";
        if (node.isTextual()) return "string";
        if (node.isBoolean()) return "boolean";
        if (node.isIntegralNumber()) return "integer";
        if (node.isFloatingPointNumber()) return "number";
        if (node.isObject()) {
            TreeMap<String, String> fields = new TreeMap<>();
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                fields.put(e.getKey(), describe(e.getValue()));
            }
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, String> e : fields.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(e.getKey()).append(':').append(e.getValue());
            }
            return sb.append('}').toString();
        }
        if (node.isArray()) {
            Set<String> elementShapes = new TreeSet<>();
            for (JsonNode elem : node) {
                elementShapes.add(describe(elem));
            }
            return "[" + String.join("|", elementShapes) + "]";
        }
        return node.getNodeType().name().toLowerCase();
    }
}
