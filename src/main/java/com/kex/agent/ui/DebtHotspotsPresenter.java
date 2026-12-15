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
import static com.kex.agent.ui.AuditFields.hotspot;
import static com.kex.agent.ui.AuditFields.hotspotColumns;
import static com.kex.agent.ui.AuditFields.source;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Les points chauds de dette de MyArchitec ({@code analyze_debt_hotspots}) : les fichiers où la
 * complexité, les alertes et les modifications se cumulent, et ceux qui changent toujours ensemble.
 *
 * <p>La couverture de tests n'est mesurée que si un rapport (JaCoCo, Cobertura) a été lu : sans lui,
 * elle est « non mesurée », jamais 0 %. Le score de risque est celui de l'outil, la vue ne le refait pas.
 */
@Component
public class DebtHotspotsPresenter implements SurfacePresenter {

    static final String TOOL = "analyze_debt_hotspots";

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
        if (result == null || !result.path("hotspots").isArray()) return Optional.empty();
        JsonNode coverage = result.path("coverage_summary");

        List<Map<String, Object>> hotspots = new ArrayList<>();
        result.get("hotspots").forEach(item -> {
            if (item.isObject() && hotspots.size() < limits.maxRows()) hotspots.add(hotspot(item));
        });
        int listed = result.get("hotspots").size();
        List<Map<String, Object>> couplings = new ArrayList<>();
        result.path("co_change_couplings").forEach(item -> {
            if (!item.isObject() || couplings.size() >= limits.maxRows()) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("a", textOr(item, "file_a", "—"));
            row.put("b", textOr(item, "file_b", "—"));
            row.put("together", number(item.get("co_changes")));
            row.put("ratio", number(item.get("coupling_ratio")));
            row.put("scope", item.path("cross_package").asBoolean(false) ? "entre paquets" : "même paquet");
            couplings.add(row);
        });
        int coupled = result.path("co_change_couplings").size();

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("source", source(result.get("source")));
        model.put("scored", counted(result.get("total_files_scored")));
        model.put("coverage", coverage(coverage));
        model.put("history", "Les modifications et le couplage viennent de l'historique Git lu : un clone "
                + "superficiel les sous-estime, et la vue ne peut pas le détecter seule.");
        model.put("hotspots", hotspots);
        model.put("hotspotsNote", listed == 0 ? "Aucun point chaud rendu par l'outil."
                : hidden(listed - hotspots.size(), "fichier", "fichiers", false, "kex.ui.a2ui.max-rows"));
        model.put("couplings", couplings);
        model.put("couplingsNote", coupled == 0 ? "Aucun couple de fichiers modifiés ensemble."
                : hidden(coupled - couplings.size(), "couple", "couples", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("title", "source", "measures", "history", "hotspots", "couplings")));
        components.add(kex("title", "Title", "text", "Points chauds de dette technique"));
        components.add(basic("source", "Text", "text", path("/source"), "variant", "caption"));
        components.add(basic("measures", "Row", "children", List.of("scored", "coverage")));
        components.add(kex("scored", "MeasuredValue", "label", "Fichiers évalués", "value", path("/scored"),
                "unit", "fichiers"));
        components.add(kex("coverage", "MeasuredValue", "label", "Couverture de lignes", "value", path("/coverage"),
                "unit", "%"));
        components.add(basic("history", "Text", "text", path("/history"), "variant", "caption"));
        components.add(kex("hotspots", "DataTable", "caption", "Fichiers les plus risqués", "rows", path("/hotspots"),
                "note", path("/hotspotsNote"), "columns", hotspotColumns()));
        components.add(kex("couplings", "DataTable", "caption", "Fichiers modifiés ensemble", "rows", path("/couplings"),
                "note", path("/couplingsNote"), "columns", List.of(column("a", "Fichier", "text"),
                        column("b", "Modifié avec", "text"), column("together", "Commits communs", "number"),
                        column("ratio", "Taux de couplage", "number"), column("scope", "Portée", "text"))));
        return Optional.of(new Presentation(components, model));
    }

    /** La couverture globale ; sans rapport lu, la raison le dit plutôt qu'un 0 %. */
    private static Map<String, Object> coverage(JsonNode summary) {
        JsonNode pct = summary.get("overall_line_coverage_pct");
        if (pct != null && pct.isNumber()) return Map.of("measured", true, "value", pct.numberValue());
        boolean read = summary.path("reports_parsed").isArray() && !summary.get("reports_parsed").isEmpty();
        return Map.of("measured", false, "reason", read ? "rapport lu, sans taux de couverture global"
                : "aucun rapport de couverture (JaCoCo, Cobertura) trouvé dans le dépôt");
    }
}
