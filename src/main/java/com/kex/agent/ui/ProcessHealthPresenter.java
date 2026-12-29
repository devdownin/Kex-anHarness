// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import static com.kex.agent.ui.A2ui.basic;
import static com.kex.agent.ui.A2ui.kex;
import static com.kex.agent.ui.A2ui.path;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * La vue de {@code kex_process_health} et de {@code kex_incident_evidence}, qui rend la même santé dans un
 * dossier daté : le statut d'un processus métier, l'activité de ses topics et
 * l'état de ses consommateurs. Le statut est celui de l'outil : la vue n'en déduit aucun.
 */
@Component
public class ProcessHealthPresenter implements SurfacePresenter {

    static final String TOOL = "kex_process_health";
    static final String EVIDENCE = "kex_incident_evidence";

    private static final Map<String, String> TONES = Map.of("OK", "ok", "WARNING", "warning", "ERROR", "danger",
            "UNKNOWN", "unknown");

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Set<String> tools() {
        return Set.of(TOOL, EVIDENCE);
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return ExplorerViews.refresh(tool, arguments);
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode data = result == null ? null : result.get("data");
        // Les « facts » du dossier redisent ces mesures en phrases : la vue ne les répète pas.
        boolean evidence = data != null && data.path("health").isObject();
        if (evidence) data = data.get("health");
        if (data == null || !data.isObject() || text(data, "process") == null || !data.path("activity").isArray()) {
            return Optional.empty();
        }
        String status = text(data, "status");
        List<JsonNode> activity = ExplorerViews.objects(data.get("activity"));
        List<JsonNode> consumers = ExplorerViews.objects(data.get("consumers"));
        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        List<String> children = new ArrayList<>(List.of("header", "explanation", "measures", "coverage"));
        ExplorerViews.header(components, model, evidence ? "Dossier d'incident" : "Santé d'un processus", text(data, "process"), status,
                status == null ? "unknown" : TONES.getOrDefault(status, "unknown"));
        components.add(basic("explanation", "Text", "text", path("/explanation")));
        components.add(basic("measures", "Row", "children", List.of("produced", "lag", "last")));
        components.add(kex("produced", "MeasuredValue", "label", "Messages produits", "value", path("/produced")));
        components.add(kex("lag", "MeasuredValue", "label", "Plus grand retard", "value", path("/lag"), "unit", "messages"));
        components.add(kex("last", "MeasuredValue", "label", "Dernière activité", "value", path("/last"),
                "format", "timestamp"));
        ExplorerViews.coverageBanner(components, model, result);
        if (!consumers.isEmpty()) {
            children.add("consumers");
            components.add(kex("consumers", "DataTable", "caption", "Consommateurs", "rows", path("/consumers"),
                    "note", path("/consumersNote"), "columns", ExplorerViews.CONSUMER_COLUMNS));
        }
        children.addAll(List.of("charts", "charts_note"));
        ExplorerViews.activityCharts(components);
        components.add(basic("charts_note", "Text", "text", path("/chartsNote"), "variant", "caption"));
        components.add(0, basic("root", "Column", "children", children));

        List<Map<String, Object>> rows = consumers.stream().limit(limits.maxRows()).map(ExplorerViews::consumer).toList();
        List<Map<String, Object>> charts = activity.stream().limit(limits.maxTables()).map(ExplorerViews::activityChart).toList();
        model.put("explanation", textOr(data, "explanation", ""));
        model.put("produced", measured(data.get("offsetsProduced")));
        model.put("lag", measured(data.get("worstRecordLag")));
        model.put("last", measured(data.get("lastActivityAt")));
        model.put("consumers", rows);
        model.put("consumersNote", hidden(consumers.size() - rows.size(), "groupe", "groupes", false, "kex.ui.a2ui.max-rows"));
        model.put("charts", charts);
        model.put("chartsNote", hidden(activity.size() - charts.size(), "graphique", "graphiques", false,
                "kex.ui.a2ui.max-tables"));
        return Optional.of(new Presentation(components, model));
    }
}
