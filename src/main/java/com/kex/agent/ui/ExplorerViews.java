// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

import static com.kex.agent.ui.A2ui.basic;
import static com.kex.agent.ui.A2ui.kex;
import static com.kex.agent.ui.A2ui.path;
import static com.kex.agent.ui.ToolResultFields.coverage;
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;
import static com.kex.agent.ui.ToolResultFields.warnings;

/**
 * Ce que les vues d'Argos Explorer ont en commun : leur en-tête, leur bandeau de couverture, la courbe
 * d'activité d'un topic et la ligne d'un consommateur, que {@code kex_process_health} assemble.
 */
final class ExplorerViews {

    static final List<Map<String, Object>> CONSUMER_COLUMNS = List.of(
            column("groupId", "Groupe", "text"),
            column("topic", "Topic", "text"),
            Map.of("key", "verdict", "label", "Verdict", "kind", "badge", "toneKey", "tone"),
            column("recordLag", "Retard (messages)", "measured"),
            Map.of("key", "lagMs", "label", "Âge", "kind", "measured", "format", "duration"),
            column("members", "Membres", "measured"),
            column("note", "Explication", "text"));

    private ExplorerViews() { }

    static Map<String, Object> column(String key, String label, String kind) {
        return Map.of("key", key, "label", label, "kind", kind);
    }

    /** Titre, sujet et verdict : le même en-tête pour chaque vue. */
    static void header(List<Map<String, Object>> components, Map<String, Object> model, String title, String subject,
                       String verdict, String tone) {
        components.add(basic("header", "Row", "children", List.of("title", "subject", "verdict"), "align", "center"));
        components.add(kex("title", "Title", "text", title));
        components.add(basic("subject", "Text", "text", path("/subject"), "variant", "caption"));
        components.add(kex("verdict", "StatusBadge", "text", path("/verdict"), "tone", path("/tone")));
        model.put("subject", subject);
        model.put("verdict", verdict == null ? "UNKNOWN" : verdict);
        model.put("tone", tone);
    }

    static void coverageBanner(List<Map<String, Object>> components, Map<String, Object> model, JsonNode result) {
        components.add(kex("coverage", "CoverageBanner", "coverage", path("/coverage"),
                "warnings", path("/warnings"), "truncated", path("/truncated")));
        model.put("coverage", coverage(result.get("coverage")));
        model.put("warnings", warnings(result.get("warnings")));
        model.put("truncated", result.path("truncated").asBoolean(false));
    }

    static List<JsonNode> objects(JsonNode array) {
        List<JsonNode> items = new ArrayList<>();
        if (array != null && array.isArray()) array.forEach(item -> {
            if (item.isObject()) items.add(item);
        });
        return items;
    }

    /** Un graphique en barres par topic, répété sur {@code /charts}. */
    static void activityCharts(List<Map<String, Object>> components) {
        components.add(basic("charts", "Column", "children", Map.of("path", "/charts", "componentId", "chart_card")));
        components.add(basic("chart_card", "Card", "child", "chart"));
        components.add(kex("chart", "TimeSeries", "caption", path("title"), "series", path("series"),
                "mark", "bar", "unit", "messages", "note", path("note"), "empty", path("empty")));
    }

    /**
     * Les comptes d'un topic, un point par intervalle. Une lecture impossible n'a pas de point — et la
     * vue dit pourquoi — plutôt qu'une ligne à zéro, qui se lirait « aucun message ». Une lecture de
     * quelques partitions seulement donne un minimum, et la note le dit.
     */
    static Map<String, Object> activityChart(JsonNode activity) {
        String topic = textOr(activity, "topic", "topic non précisé");
        Number start = number(activity.get("windowStartMs"));
        Number bucket = number(activity.get("bucketMs"));
        List<Map<String, Object>> points = new ArrayList<>();
        if (start != null && bucket != null && wasRead(activity)) {
            long at = start.longValue();
            for (JsonNode count : activity.path("counts")) {
                Map<String, Object> point = new LinkedHashMap<>();
                point.put("at", at);
                point.put("value", number(count));
                points.add(point);
                at += bucket.longValue();
            }
        }
        List<String> notes = new ArrayList<>();
        if (bucket != null && !points.isEmpty()) notes.add("Une barre par tranche de " + duration(bucket.longValue()) + ".");
        String floor = floor(activity);
        if (floor != null && !points.isEmpty()) notes.add(floor);
        if (text(activity, "note") != null) notes.add(text(activity, "note"));
        Map<String, Object> chart = new LinkedHashMap<>();
        chart.put("title", topic);
        chart.put("series", List.of(Map.of("label", "Messages produits", "style", "measured", "points", points)));
        chart.put("note", String.join(" ", notes));
        chart.put("empty", "Activité non mesurée : ce n’est pas une absence de messages.");
        return chart;
    }

    static boolean wasRead(JsonNode activity) {
        Number read = number(activity.get("partitionsMeasured"));
        return read != null && read.intValue() > 0;
    }

    /** La phrase d'un relevé partiel, ou {@code null} quand toutes les partitions ont été lues. */
    static String floor(JsonNode activity) {
        if (activity.path("complete").asBoolean(false)) return null;
        Number read = number(activity.get("partitionsMeasured"));
        Number total = number(activity.get("partitionsTotal"));
        return read == null || total == null ? "Lecture partielle : ces comptes sont un minimum."
                : read + " partition" + (read.intValue() > 1 ? "s lues" : " lue") + " sur " + total
                        + " : ces comptes sont un minimum.";
    }

    static Map<String, Object> consumer(JsonNode consumer) {
        String verdict = text(consumer, "verdict");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("groupId", textOr(consumer, "groupId", "groupe sans nom"));
        row.put("topic", text(consumer, "topic"));
        row.put("verdict", verdict == null ? "UNKNOWN" : verdict);
        row.put("tone", ConsumerLagPresenter.tone(verdict));
        row.put("recordLag", measured(consumer.get("recordLag")));
        row.put("lagMs", measured(consumer.get("lagMs")));
        row.put("members", measured(consumer.get("assignedMembers")));
        row.put("note", text(consumer, "diagnosis"));
        return row;
    }

    static List<SurfaceAction> refresh(String tool, Map<String, Object> arguments) {
        return arguments == null ? List.of()
                : List.of(new SurfaceAction(SurfaceAction.REFRESH, "Rafraîchir", tool, arguments));
    }

    static String duration(long millis) {
        if (millis % 86_400_000 == 0) return millis / 86_400_000 + " j";
        if (millis % 3_600_000 == 0) return millis / 3_600_000 + " h";
        if (millis % 60_000 == 0) return millis / 60_000 + " min";
        return millis % 1000 == 0 ? millis / 1000 + " s" : millis + " ms";
    }
}
