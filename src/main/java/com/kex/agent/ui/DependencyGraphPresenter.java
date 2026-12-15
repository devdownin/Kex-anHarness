// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import static com.kex.agent.ui.A2ui.basic;
import static com.kex.agent.ui.A2ui.kex;
import static com.kex.agent.ui.A2ui.path;
import static com.kex.agent.ui.AuditFields.column;
import static com.kex.agent.ui.AuditFields.counted;
import static com.kex.agent.ui.AuditFields.source;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Le graphe de dépendances de MyArchitec ({@code dependency_graph}) : les cycles que Tarjan a trouvés
 * entre modules et entre paquets, et les paquets par lesquels tout passe.
 *
 * <p>Un graphe que l'outil n'a pas rendu n'a pas « zéro cycle » : sa ligne dit qu'il manque. Un cycle
 * est lu sans le préfixe commun de ses paquets, qui le rendait illisible, et ce préfixe est nommé.
 */
@Component
public class DependencyGraphPresenter implements SurfacePresenter {

    static final String TOOL = "dependency_graph";

    private static final Map<String, String> GRAPHS = Map.of("module_graph", "Modules", "package_graph", "Paquets");

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return arguments == null ? List.of()
                : List.of(new SurfaceAction(SurfaceAction.REFRESH, "Rafraîchir", TOOL, arguments));
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        if (result == null || !result.path("module_graph").isObject() && !result.path("package_graph").isObject()) {
            return Optional.empty();
        }
        List<Map<String, Object>> graphs = new ArrayList<>();
        List<Map<String, Object>> cycles = new ArrayList<>();
        List<Map<String, Object>> hubs = new ArrayList<>();
        int cycleCount = 0;
        int hubCount = 0;
        for (String key : List.of("module_graph", "package_graph")) {
            JsonNode graph = result.get(key);
            String label = GRAPHS.get(key);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("graph", label);
            boolean present = graph != null && graph.isObject();
            row.put("nodes", present ? size(graph.get("nodes")) : unread());
            row.put("edges", present ? size(graph.get("edges")) : unread());
            row.put("cycles", present ? size(graph.get("cycles")) : unread());
            graphs.add(row);
            if (!present) continue;
            for (JsonNode cycle : graph.path("cycles")) {
                cycleCount++;
                if (cycles.size() >= limits.maxRows()) continue;
                cycles.add(cycle(label, strings(cycle)));
            }
            for (JsonNode hub : graph.path("top_hubs")) {
                hubCount++;
                if (hubs.size() >= limits.maxRows() || !hub.isObject()) continue;
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("graph", label);
                line.put("node", textOr(hub, "node", "—"));
                line.put("fanIn", number(hub.get("fan_in")));
                line.put("fanOut", number(hub.get("fan_out")));
                line.put("instability", number(hub.get("instability")));
                hubs.add(line);
            }
        }

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("source", source(result.get("source")));
        model.put("verdict", cycleCount == 0 ? "aucun cycle" : cycleCount + (cycleCount > 1 ? " cycles" : " cycle"));
        model.put("verdictTone", cycleCount == 0 ? "ok" : "warning");
        model.put("graphs", graphs);
        model.put("cycles", cycles);
        model.put("cyclesNote", cycleCount == 0 ? "Aucun cycle dans les graphes rendus par l'outil."
                : hidden(cycleCount - cycles.size(), "cycle", "cycles", false, "kex.ui.a2ui.max-rows"));
        model.put("hubs", hubs);
        model.put("hubsNote", hubCount == 0 ? "Aucun point de passage rendu par l'outil."
                : hidden(hubCount - hubs.size(), "paquet", "paquets", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "source", "graphs", "cycles", "hubs")));
        components.add(basic("header", "Row", "children", List.of("title", "verdict"), "align", "center"));
        components.add(kex("title", "Title", "text", "Dépendances et cycles"));
        components.add(kex("verdict", "StatusBadge", "text", path("/verdict"), "tone", path("/verdictTone")));
        components.add(basic("source", "Text", "text", path("/source"), "variant", "caption"));
        components.add(kex("graphs", "DataTable", "caption", "Graphes analysés", "rows", path("/graphs"),
                "columns", List.of(column("graph", "Graphe", "text"),
                        Map.of("key", "nodes", "label", "Nœuds", "kind", "measured"),
                        Map.of("key", "edges", "label", "Dépendances", "kind", "measured"),
                        Map.of("key", "cycles", "label", "Cycles", "kind", "measured"))));
        components.add(kex("cycles", "DataTable", "caption", "Cycles (algorithme de Tarjan)", "rows", path("/cycles"),
                "note", path("/cyclesNote"), "columns", List.of(column("graph", "Graphe", "text"),
                        column("size", "Membres", "number"), column("root", "Préfixe commun", "text"),
                        column("members", "Composants du cycle", "text"))));
        components.add(kex("hubs", "DataTable", "caption", "Points de passage (couplage)", "rows", path("/hubs"),
                "note", path("/hubsNote"), "columns", List.of(column("graph", "Graphe", "text"),
                        column("node", "Composant", "text"), column("fanIn", "Dépendants", "number"),
                        column("fanOut", "Dépendances", "number"), column("instability", "Instabilité", "number"))));
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> size(JsonNode node) {
        return node != null && node.isArray() ? Map.of("measured", true, "value", node.size()) : unread();
    }

    private static Map<String, Object> unread() {
        return counted(null);
    }

    /** Les membres d'un cycle sans leur préfixe commun, que la colonne voisine nomme une fois. */
    static Map<String, Object> cycle(String graph, List<String> members) {
        String root = commonPrefix(members);
        List<String> shown = new ArrayList<>();
        for (String member : members) {
            String rest = member.length() > root.length() ? member.substring(root.length() + 1) : "";
            shown.add(rest.isEmpty() ? "(racine)" : rest);
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("graph", graph);
        row.put("size", members.size());
        row.put("root", root.isEmpty() ? "—" : root);
        row.put("members", String.join(" · ", shown));
        return row;
    }

    /** Le plus long préfixe commun coupé à un point : {@code com.acme} plutôt que {@code com.acm}. */
    static String commonPrefix(List<String> members) {
        if (members.size() < 2) return "";
        String prefix = members.get(0);
        for (String member : members) {
            while (!prefix.isEmpty() && !(member.equals(prefix) || member.startsWith(prefix + "."))) {
                int dot = prefix.lastIndexOf('.');
                prefix = dot < 0 ? "" : prefix.substring(0, dot);
            }
        }
        return prefix;
    }
}
