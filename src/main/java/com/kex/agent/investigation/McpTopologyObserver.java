// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;

/**
 * Observation par les outils de lecture de Kafka SQL Explorer, à travers le catalogue MCP — donc sous
 * la même politique d'outils, le même disjoncteur et le même masquage que l'agent (ADR-03) :
 * <ul>
 *   <li>{@code kex_describe_topic} : nombre de partitions et groupes vus sur le topic ;</li>
 *   <li>{@code kex_consumer_lag} : verdict de chaque groupe ({@code CAUGHT_UP}, {@code STALLED}…).</li>
 * </ul>
 * Un outil que la politique ne déclare pas en lecture seule n'est pas appelé. La rétention n'est pas
 * observée : {@code kex_describe_topic} ne la rend pas, et elle n'est pas devinée.
 */
public final class McpTopologyObserver implements TopologyObserver {

    static final String DESCRIBE = "kex_describe_topic";
    static final String LAG = "kex_consumer_lag";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final McpToolCatalog catalog;
    private final String connection;

    public McpTopologyObserver(McpToolCatalog catalog, String connection) {
        this.catalog = catalog;
        this.connection = connection;
    }

    @Override
    public Observed observe(String topic) {
        List<String> missing = new ArrayList<>();
        Integer partitions = null;
        Map<String, String> groups = new LinkedHashMap<>();
        Map<String, Object> described = read(DESCRIBE, Map.of("topic", topic), missing);
        if (described != null) {
            if (described.get("partitions") instanceof Number number) partitions = number.intValue();
            if (described.get("consumerGroups") instanceof List<?> names) {
                names.forEach(name -> groups.put(String.valueOf(name), null));
            }
        }
        Map<String, Object> lag = read(LAG, Map.of("topic", topic), missing);
        if (lag != null && lag.get("groups") instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof Map<?, ?> group && group.get("groupId") != null) {
                    groups.put(String.valueOf(group.get("groupId")),
                            group.get("verdict") == null ? null : String.valueOf(group.get("verdict")));
                }
            }
        }
        return new Observed(partitions, groups, missing);
    }

    /** Le champ {@code data} du résultat, ou {@code null} avec la raison ajoutée à {@code missing}. */
    private Map<String, Object> read(String tool, Map<String, Object> arguments, List<String> missing) {
        if (!catalog.isReadOnly(connection, tool)) {
            missing.add(tool + " : non autorisé en lecture seule sur " + connection);
            return null;
        }
        try {
            McpToolResult result = catalog.call(connection, tool, arguments);
            if (result.error()) {
                missing.add(tool + " : en erreur");
                return null;
            }
            Map<String, Object> body = body(result);
            if (body != null && body.get("data") instanceof Map<?, ?> data) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) data;
                return typed;
            }
            missing.add(tool + " : réponse sans données");
            return null;
        }
        catch (RuntimeException ex) {
            missing.add(tool + " : " + ex.getClass().getSimpleName());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(McpToolResult result) {
        if (result.structuredContent() instanceof Map<?, ?> structured) return (Map<String, Object>) structured;
        for (String text : result.content()) {
            try {
                return JSON.readValue(text, new TypeReference<Map<String, Object>>() { });
            }
            catch (Exception ignored) {
                // Un bloc de texte qui n'est pas du JSON : le suivant peut l'être.
            }
        }
        return null;
    }
}
