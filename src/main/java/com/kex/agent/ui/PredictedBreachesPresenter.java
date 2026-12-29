// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.Comparator;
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
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * La vue de {@code kex_list_predicted_threshold_breaches} : les séries dont la prévision franchit leur
 * seuil, puis celles qui ne le franchissent pas et celles qu'on n'a pas pu évaluer.
 */
@Component
public class PredictedBreachesPresenter implements SurfacePresenter {

    static final String TOOL = "kex_list_predicted_threshold_breaches";

    private static final List<String> ORDER = List.of("BREACH", "NOT_EVALUATED", "NO_BREACH", "NO_POLICY");
    private static final Map<String, String> LABELS = Map.of("BREACH", "Franchissement prévu",
            "NO_BREACH", "Pas de franchissement", "NOT_EVALUATED", "Non évalué", "NO_POLICY", "Sans seuil");
    private static final Map<String, String> TONES = Map.of("BREACH", "danger", "NO_BREACH", "ok",
            "NO_POLICY", "info");

    private static final List<Map<String, Object>> COLUMNS = List.of(
            column("series", "Série", "text"),
            Map.of("key", "outcome", "label", "Résultat", "kind", "badge", "toneKey", "tone"),
            column("threshold", "Seuil", "measured"),
            column("bound", "Borne prudente prévue", "measured"),
            Map.of("key", "until", "label", "Avant le", "kind", "measured", "format", "timestamp"),
            column("note", "Explication", "text"));

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return ExplorerViews.refresh(tool, arguments);
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        if (result == null || !result.path("data").isArray()) return Optional.empty();
        List<JsonNode> series = ExplorerViews.objects(result.get("data"));
        series.sort(Comparator.comparingInt(item -> rank(text(item, "outcome"))));
        long breaches = series.stream().filter(item -> "BREACH".equals(text(item, "outcome"))).count();
        boolean complete = Boolean.TRUE.equals(Optional.ofNullable(ToolResultFields.coverage(result.get("coverage")))
                .map(coverage -> coverage.get("complete")).orElse(false));
        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "coverage", "series")));
        ExplorerViews.header(components, model, "Seuils bientôt franchis",
                series.size() + (series.size() > 1 ? " séries suivies" : " série suivie"),
                breaches > 0 ? breaches + (breaches > 1 ? " FRANCHISSEMENTS PRÉVUS" : " FRANCHISSEMENT PRÉVU")
                        : complete ? "AUCUN PRÉVU" : "INCOMPLET",
                breaches > 0 ? "danger" : complete ? "ok" : "unknown");
        ExplorerViews.coverageBanner(components, model, result);
        components.add(kex("series", "DataTable", "caption", "Séries évaluées", "rows", path("/series"),
                "note", path("/seriesNote"), "columns", COLUMNS));
        List<Map<String, Object>> rows = series.stream().limit(limits.maxRows()).map(PredictedBreachesPresenter::row).toList();
        model.put("series", rows);
        model.put("seriesNote", series.isEmpty() ? "Aucune série à évaluer."
                : hidden(series.size() - rows.size(), "série", "séries", true, "kex.ui.a2ui.max-rows"));
        return Optional.of(new Presentation(components, model));
    }

    private static int rank(String outcome) {
        int rank = ORDER.indexOf(outcome);
        return rank < 0 ? ORDER.size() : rank;
    }

    private static Map<String, Object> row(JsonNode item) {
        String outcome = textOr(item, "outcome", "NOT_EVALUATED");
        JsonNode breach = item.path("breach");
        JsonNode threshold = breach.path("threshold");
        String id = textOr(item, "seriesId", "série sans nom");
        String reason = textOr(item, "reason", "");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("series", id.length() > 12 ? id.substring(0, 12) + "…" : id);
        row.put("outcome", LABELS.getOrDefault(outcome, outcome));
        row.put("tone", TONES.getOrDefault(outcome, "unknown"));
        row.put("threshold", value(threshold.get("threshold"), reason));
        row.put("bound", value(threshold.get("confidenceBound"), reason));
        row.put("until", value(breach.get("windowEndAt"), reason));
        row.put("note", "SHADOW".equals(text(threshold, "visibility"))
                ? reason + " (mode observation : aucune alerte ni action)" : reason);
        return row;
    }

    /** Sans évaluation, la raison de l'outil vaut mieux que « absent du résultat ». */
    private static Map<String, Object> value(JsonNode node, String reason) {
        return node != null && node.isNumber() || reason.isEmpty() ? measured(node)
                : Map.of("measured", false, "reason", reason);
    }
}
