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
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.textOr;

/** La vue de {@code kex_topic_activity} : combien de messages, quand, et quels topics se sont tus. */
@Component
public class TopicActivityPresenter implements SurfacePresenter {

    static final String TOOL = "kex_topic_activity";

    private static final List<Map<String, Object>> COLUMNS = List.of(
            Map.of("key", "topic", "label", "Topic", "kind", "link", "hrefKey", "href"),
            column("produced", "Messages produits", "measured"),
            Map.of("key", "lastMessageAt", "label", "Dernier message", "kind", "measured", "format", "timestamp"),
            column("silentBuckets", "Tranches sans message", "number"),
            column("reading", "Lecture", "text"));

    private final ExplorerLinks links;

    public TopicActivityPresenter(ExplorerLinks links) {
        this.links = links;
    }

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
        if (result == null || !result.path("data").isArray()) return Optional.empty();
        List<JsonNode> topics = ExplorerViews.objects(result.get("data"));
        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("title", "coverage", "topics", "charts", "charts_note")));
        components.add(kex("title", "Title", "text", "Activité des topics"));
        ExplorerViews.coverageBanner(components, model, result);
        components.add(kex("topics", "DataTable", "caption", "Topics lus", "rows", path("/topics"),
                "note", path("/topicsNote"), "columns", COLUMNS));
        ExplorerViews.activityCharts(components);
        components.add(basic("charts_note", "Text", "text", path("/chartsNote"), "variant", "caption"));

        List<Map<String, Object>> rows = topics.stream().limit(limits.maxRows()).map(this::row).toList();
        List<Map<String, Object>> charts = topics.stream().limit(limits.maxTables()).map(ExplorerViews::activityChart).toList();
        model.put("topics", rows);
        model.put("topicsNote", hidden(topics.size() - rows.size(), "topic", "topics", false, "kex.ui.a2ui.max-rows"));
        model.put("charts", charts);
        model.put("chartsNote", hidden(topics.size() - charts.size(), "graphique", "graphiques", false,
                "kex.ui.a2ui.max-tables"));
        return Optional.of(new Presentation(components, model));
    }

    private Map<String, Object> row(JsonNode topic) {
        boolean read = ExplorerViews.wasRead(topic);
        String floor = ExplorerViews.floor(topic);
        String name = textOr(topic, "topic", "topic non précisé");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("topic", name);
        row.put("href", links.topic(name));
        row.put("produced", read ? measured(topic.get("offsetsProduced"))
                : Map.of("measured", false, "reason", textOr(topic, "note", "aucune partition lue")));
        row.put("lastMessageAt", measured(topic.get("lastMessageAt")));
        // Une tranche vide dans une lecture partielle ne prouve pas un silence.
        row.put("silentBuckets", read && floor == null ? number(topic.get("silentBuckets")) : null);
        row.put("reading", !read ? "Non lue" : floor == null ? "Complète" : floor);
        return row;
    }
}
