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
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Les vues de {@code kex_metric_history} et {@code kex_forecast_metric} : la courbe mesurée, et la
 * prévision à sa suite quand il y en a une.
 *
 * <p>La bande de confiance n'est tracée que pour la stratégie {@code TIMESFM} : Explorer dit des autres
 * qu'elles n'ont pas d'intervalle calibré, et une bande les ferait passer pour sûres d'elles.
 */
@Component
public class MetricSeriesPresenter implements SurfacePresenter {

    static final String HISTORY = "kex_metric_history";
    static final String FORECAST = "kex_forecast_metric";
    private static final String CALIBRATED = "TIMESFM";

    @Override
    public String tool() {
        return HISTORY;
    }

    @Override
    public Set<String> tools() {
        return Set.of(HISTORY, FORECAST);
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return ExplorerViews.refresh(tool, arguments);
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode data = result == null ? null : result.get("data");
        if (data == null || !data.path("measured").isBoolean()) return Optional.empty();
        JsonNode value = data.get("value");
        boolean read = data.get("measured").booleanValue() && value != null && value.isObject();
        boolean forecast = read && value.has("strategy");
        JsonNode history = !read ? null : forecast ? value.get("context") : value;
        if (read && !forecast && !value.path("points").isArray()) return Optional.empty();

        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "reason", "coverage", "chart", "facts")));
        String state = read ? text(value, forecast ? "state" : "status") : null;
        ExplorerViews.header(components, model, forecast ? "Prévision d'une métrique" : "Historique d'une métrique",
                series(history), read ? state : "NON MESURÉ", !read || state == null ? "unknown" : "READY".equals(state) ? "ok" : "warning");
        components.add(basic("reason", "Text", "text", path("/reason")));
        model.put("reason", read ? textOr(value, "reason", "") : textOr(data, "reason", "Raison non donnée par l'outil."));
        ExplorerViews.coverageBanner(components, model, result);
        components.add(kex("chart", "TimeSeries", "caption", path("/chart/title"), "series", path("/chart/series"),
                "band", path("/chart/band"), "unit", path("/chart/unit"), "note", path("/chart/note"),
                "empty", "Aucun point mesuré à tracer."));
        components.add(basic("facts", "Text", "text", path("/facts"), "variant", "caption"));
        model.put("chart", chart(history, forecast ? value : null));
        model.put("facts", facts(history));
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> chart(JsonNode history, JsonNode record) {
        List<Map<String, Object>> series = new ArrayList<>();
        series.add(Map.of("label", "Mesuré", "style", "measured", "points", points(history, "endAt", "value")));
        List<Map<String, Object>> band = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (record != null) {
            JsonNode forecast = record.get("forecast");
            String strategy = textOr(record, "strategy", "inconnue");
            if (forecast != null && forecast.isObject()) {
                series.add(Map.of("label", "Prévu", "style", "projected", "points", points(forecast, "at", "central")));
                if (CALIBRATED.equals(strategy)) {
                    for (JsonNode point : forecast.path("points")) {
                        Number at = number(point.get("at"));
                        Number low = number(point.get("q10"));
                        Number high = number(point.get("q90"));
                        if (at != null && low != null && high != null) band.add(Map.of("at", at, "low", low, "high", high));
                    }
                    if (!band.isEmpty()) notes.add("Bande : 80 % des valeurs attendues (q10 à q90).");
                }
                else {
                    notes.add("Méthode de repli " + strategy + " : sans intervalle de confiance calibré.");
                }
            }
            else {
                notes.add("Aucune prévision disponible.");
            }
            if ("SHADOW".equals(text(record, "visibility"))) notes.add("Mode observation : aucune alerte ni action.");
        }
        Map<String, Object> chart = new LinkedHashMap<>();
        chart.put("title", record == null ? "Historique préparé" : "Historique et prévision");
        chart.put("series", series);
        chart.put("band", band);
        chart.put("unit", history == null ? "" : textOr(history, "outputUnit", ""));
        chart.put("note", String.join(" ", notes));
        return chart;
    }

    /** Une valeur nulle reste nulle : la courbe s'interrompt, elle ne rejoint pas zéro. */
    private static List<Map<String, Object>> points(JsonNode source, String at, String value) {
        List<Map<String, Object>> points = new ArrayList<>();
        for (JsonNode point : ExplorerViews.objects(source == null ? null : source.get("points"))) {
            Number instant = number(point.get(at));
            if (instant == null) continue;
            Map<String, Object> copy = new LinkedHashMap<>();
            copy.put("at", instant);
            copy.put("value", number(point.get(value)));
            points.add(copy);
        }
        return points;
    }

    private static String facts(JsonNode history) {
        if (history == null) return "";
        List<String> facts = new ArrayList<>();
        fact(facts, history, "observedPoints", "point observé", "points observés");
        fact(facts, history, "missingPoints", "point manquant", "points manquants");
        fact(facts, history, "imputedPoints", "point estimé", "points estimés");
        return String.join(" · ", facts);
    }

    private static void fact(List<String> facts, JsonNode history, String field, String one, String many) {
        Number count = number(history.get(field));
        if (count != null) facts.add(count + " " + (count.longValue() > 1 ? many : one));
    }

    /** L'identifiant d'une série est une empreinte : ses premiers caractères suffisent à la reconnaître. */
    private static String series(JsonNode history) {
        String id = history == null ? null : text(history, "seriesId");
        return id == null ? "" : "Série " + (id.length() > 12 ? id.substring(0, 12) + "…" : id);
    }
}
