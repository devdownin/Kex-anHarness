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
import static com.kex.agent.ui.ExplorerViews.column;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * La vue de {@code kex_sql_query} : les lignes que la requête a rendues, telles quelles. Les nombres
 * gardent leurs chiffres exacts — un montant arrondi à l'affichage serait un autre montant — et une
 * valeur nulle se lit {@code NULL}, pas une case vide.
 */
@Component
public class SqlResultPresenter implements SurfacePresenter {

    static final String TOOL = "kex_sql_query";
    static final int MAX_COLUMNS = 12;
    static final int MAX_CELL = 300;

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return ExplorerViews.refresh(TOOL, arguments);
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode data = result == null ? null : result.get("data");
        if (data == null || !data.path("columns").isArray() || !data.path("rows").isArray()) return Optional.empty();
        List<String> names = new ArrayList<>();
        data.get("columns").forEach(name -> { if (name.isTextual()) names.add(name.textValue()); });
        // Un EXPLAIN ou une requête sans colonne n'a pas de tableau : la réponse texte suffit.
        if (names.isEmpty()) return Optional.empty();
        List<String> shown = names.subList(0, Math.min(MAX_COLUMNS, names.size()));
        List<JsonNode> all = ExplorerViews.objects(data.get("rows"));
        List<Map<String, Object>> rows = all.stream().limit(limits.maxRows()).map(row -> row(row, shown)).toList();

        List<Map<String, Object>> columns = new ArrayList<>();
        // Une clé neutre : un nom de colonne SQL peut contenir n'importe quoi, l'en-tête seul le porte.
        for (int index = 0; index < shown.size(); index++) columns.add(column("c" + index, shown.get(index), "text"));

        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("title", "summary", "coverage", "rows")));
        components.add(kex("title", "Title", "text", "Résultat de la requête"));
        components.add(basic("summary", "Text", "text", path("/summary"), "variant", "caption"));
        ExplorerViews.coverageBanner(components, model, result);
        components.add(kex("rows", "DataTable", "rows", path("/rows"), "note", path("/note"), "columns", columns));
        model.put("summary", all.size() + (all.size() > 1 ? " lignes rendues" : " ligne rendue") + " · moteur "
                + textOr(data, "engine", "non précisé"));
        model.put("rows", rows);
        List<String> notes = new ArrayList<>();
        if (rows.size() < all.size()) {
            notes.add(hidden(all.size() - rows.size(), "ligne", "lignes", true, "kex.ui.a2ui.max-rows"));
        }
        if (shown.size() < names.size()) {
            notes.add((names.size() - shown.size()) + " colonnes de plus dans le résultat, non affichées ici");
        }
        if (data.hasNonNull("changelog")) {
            notes.add("Des lignes remplacent ou retirent les précédentes : la liste est un journal, pas un état final");
        }
        model.put("note", notes.isEmpty() ? (rows.isEmpty() ? "La requête n'a rendu aucune ligne." : "")
                : String.join(" · ", notes));
        return Optional.of(new Presentation(components, model));
    }

    /** Sans exposant, sauf quand l'écrire en toutes lettres prendrait des milliers de chiffres. */
    private static String decimal(JsonNode value) {
        java.math.BigDecimal number = value.decimalValue();
        return Math.abs(number.scale()) > 100 ? number.toString() : number.toPlainString();
    }

    private static Map<String, Object> row(JsonNode row, List<String> names) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (int index = 0; index < names.size(); index++) {
            JsonNode value = row.get(names.get(index));
            String text = value == null ? null : value.isNull() ? "NULL" : value.isBigDecimal() ? decimal(value)
                    : value.isValueNode() ? value.asText() : value.toString();
            copy.put("c" + index, text == null || text.length() <= MAX_CELL ? text : text.substring(0, MAX_CELL) + "…");
        }
        return copy;
    }
}
