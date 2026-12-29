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
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * La vue de {@code kex_compare_windows} : deux périodes égales côte à côte, topic par topic, puis la perte
 * entre deux étapes voisines.
 */
@Component
public class WindowsComparisonPresenter implements SurfacePresenter {

    static final String TOOL = "kex_compare_windows";

    private static final Map<String, String> TRENDS = Map.of("STABLE", "Stable", "STARTED", "A démarré",
            "STOPPED", "S'est arrêté", "INCREASING", "En hausse", "DECREASING", "En baisse", "UNKNOWN", "Non mesuré");

    /** Hausse et baisse ne sont ni bonnes ni mauvaises en soi ; seul un arrêt appelle un regard. */
    private static final Map<String, String> TONES = Map.of("STOPPED", "warning", "UNKNOWN", "unknown");

    private static final List<Map<String, Object>> TOPICS = List.of(
            Map.of("key", "topic", "label", "Topic", "kind", "link", "hrefKey", "href"),
            column("previous", "Messages avant", "measured"),
            column("recent", "Messages après", "measured"),
            Map.of("key", "change", "label", "Variation", "kind", "measured", "unit", "%"),
            Map.of("key", "trend", "label", "Tendance", "kind", "badge", "toneKey", "tone"),
            column("silent", "Tranches vides après", "measured"));

    private static final List<Map<String, Object>> STAGES = List.of(
            column("stage", "Passage", "text"),
            Map.of("key", "previous", "label", "Écart avant", "kind", "measured", "unit", "%"),
            Map.of("key", "recent", "label", "Écart après", "kind", "measured", "unit", "%"),
            Map.of("key", "change", "label", "Évolution", "kind", "measured", "unit", "points"));

    private final ExplorerLinks links;

    public WindowsComparisonPresenter(ExplorerLinks links) {
        this.links = links;
    }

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
        JsonNode data = result == null ? null : result.get("data");
        if (data == null || !data.path("topics").isArray() || !data.has("recentStartMs")) return Optional.empty();
        List<JsonNode> topics = ExplorerViews.objects(data.get("topics"));
        List<JsonNode> stages = ExplorerViews.objects(data.get("stages"));
        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        List<String> children = new ArrayList<>(List.of("title", "periods", "coverage", "topics"));
        components.add(kex("title", "Title", "text", "Avant et après"));
        components.add(basic("periods", "Row", "children", List.of("from", "middle", "to")));
        components.add(kex("from", "MeasuredValue", "label", "Début de la période avant", "value", path("/from"),
                "format", "timestamp"));
        components.add(kex("middle", "MeasuredValue", "label", "Bascule", "value", path("/middle"), "format", "timestamp"));
        components.add(kex("to", "MeasuredValue", "label", "Fin de la période après", "value", path("/to"),
                "format", "timestamp"));
        ExplorerViews.coverageBanner(components, model, result);
        components.add(kex("topics", "DataTable", "caption", "Activité par topic", "rows", path("/topics"),
                "note", path("/topicsNote"), "columns", TOPICS));
        if (!stages.isEmpty()) {
            children.add("stages");
            components.add(kex("stages", "DataTable", "caption", "Écart entre étapes voisines", "rows", path("/stages"),
                    "note", path("/stagesNote"), "columns", STAGES));
        }
        children.add("explanation");
        components.add(basic("explanation", "Text", "text", path("/explanation"), "variant", "caption"));
        components.add(0, basic("root", "Column", "children", children));

        List<Map<String, Object>> rows = topics.stream().limit(limits.maxRows()).map(this::topic).toList();
        List<Map<String, Object>> passages = stages.stream().limit(limits.maxRows()).map(WindowsComparisonPresenter::stage).toList();
        model.put("from", measured(data.get("previousStartMs")));
        model.put("middle", measured(data.get("recentStartMs")));
        model.put("to", measured(data.get("recentEndMs")));
        model.put("topics", rows);
        model.put("topicsNote", hidden(topics.size() - rows.size(), "topic", "topics", false, "kex.ui.a2ui.max-rows"));
        model.put("stages", passages);
        model.put("stagesNote", hidden(stages.size() - passages.size(), "passage", "passages", false, "kex.ui.a2ui.max-rows"));
        model.put("explanation", textOr(data, "explanation", ""));
        return Optional.of(new Presentation(components, model));
    }

    private Map<String, Object> topic(JsonNode topic) {
        String trend = textOr(topic, "activityTrend", "UNKNOWN");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("topic", textOr(topic, "topic", "topic non précisé"));
        row.put("href", links.topic(text(topic, "topic")));
        row.put("previous", window(topic.get("previous"), "offsetsProduced"));
        row.put("recent", window(topic.get("recent"), "offsetsProduced"));
        row.put("change", rounded(topic.get("activityChangePercent")));
        row.put("trend", TRENDS.getOrDefault(trend, trend));
        row.put("tone", TONES.getOrDefault(trend, "info"));
        row.put("silent", window(topic.get("recent"), "silentBuckets"));
        return row;
    }

    /** Une période non mesurée garde sa raison, au lieu d'un compte absent. */
    private static Map<String, Object> window(JsonNode window, String field) {
        return window != null && window.path("measured").asBoolean(false)
                ? measured(window.path("value").get(field)) : measured(window);
    }

    private static Map<String, Object> stage(JsonNode stage) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("stage", textOr(stage, "upstream", "?") + " → " + textOr(stage, "downstream", "?"));
        row.put("previous", rounded(stage.get("previousDropPercent")));
        row.put("recent", rounded(stage.get("recentDropPercent")));
        row.put("change", rounded(stage.get("changePoints")));
        return row;
    }

    /** Au dixième : au-delà, un pourcentage tiré de deux comptes affiche une précision qu'il n'a pas. */
    private static Map<String, Object> rounded(JsonNode node) {
        Map<String, Object> measure = measured(node);
        return measure.get("value") instanceof Number value
                ? Map.of("measured", true, "value", Math.round(value.doubleValue() * 10) / 10.0) : measure;
    }
}
