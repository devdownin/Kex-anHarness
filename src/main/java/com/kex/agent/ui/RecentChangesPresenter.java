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
import static com.kex.agent.ui.ToolResultFields.instant;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * La vue de {@code kex_recent_changes} : ce qui a bougé sur des topics et leurs groupes. Explorer date un
 * changement par deux relevés, pas par l'instant où il s'est produit : la vue garde les deux bornes.
 */
@Component
public class RecentChangesPresenter implements SurfacePresenter {

    static final String TOOL = "kex_recent_changes";

    private static final Map<String, String> KINDS = Map.of("TOPIC_CREATED", "Topic créé",
            "TOPIC_DELETED", "Topic supprimé", "PARTITIONS_CHANGED", "Nombre de partitions",
            "CONFIG_CHANGED", "Configuration", "GROUP_APPEARED", "Groupe apparu",
            "GROUP_DISAPPEARED", "Groupe disparu", "OFFSETS_MOVED_BACK", "Retour en arrière des offsets",
            "MEMBERS_JOINED", "Membres arrivés", "MEMBERS_LEFT", "Membres partis");

    private static final List<Map<String, Object>> COLUMNS = List.of(
            Map.of("key", "topic", "label", "Topic", "kind", "link", "hrefKey", "href"),
            column("kind", "Changement", "text"),
            column("subject", "Sur", "text"),
            column("before", "Avant", "text"),
            column("after", "Après", "text"),
            Map.of("key", "observedAfter", "label", "Entre", "kind", "measured", "format", "timestamp"),
            Map.of("key", "observedBy", "label", "Et", "kind", "measured", "format", "timestamp"));

    private static final List<Map<String, Object>> WATCHED = List.of(column("topic", "Topic", "text"),
            Map.of("key", "since", "label", "Observé depuis", "kind", "measured", "format", "timestamp"),
            column("readings", "Relevés", "number"));

    private final ExplorerLinks links;

    public RecentChangesPresenter(ExplorerLinks links) {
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
        if (data == null || !data.path("changes").isArray()) return Optional.empty();
        List<JsonNode> changes = ExplorerViews.objects(data.get("changes"));
        List<JsonNode> watched = ExplorerViews.objects(data.get("observations"));
        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("title", "coverage", "changes", "watched")));
        components.add(kex("title", "Title", "text", "Changements récents"));
        ExplorerViews.coverageBanner(components, model, result);
        components.add(kex("changes", "DataTable", "caption", "Ce qui a changé", "rows", path("/changes"),
                "note", path("/changesNote"), "columns", COLUMNS));
        components.add(kex("watched", "DataTable", "caption", "Topics surveillés", "rows", path("/watched"),
                "note", path("/watchedNote"), "columns", WATCHED));
        List<Map<String, Object>> rows = changes.stream().limit(limits.maxRows()).map(this::row).toList();
        List<Map<String, Object>> topics = watched.stream().limit(limits.maxRows()).map(RecentChangesPresenter::topic).toList();
        model.put("changes", rows);
        model.put("changesNote", !changes.isEmpty()
                ? hidden(changes.size() - rows.size(), "changement", "changements", false, "kex.ui.a2ui.max-rows")
                : "EXHAUSTED".equals(text(result.get("coverage"), "stopReason")) ? "Aucun changement relevé."
                : "Aucun changement relevé, mais la période n'est pas entièrement couverte : ce n'est pas une preuve.");
        model.put("watched", topics);
        model.put("watchedNote", hidden(watched.size() - topics.size(), "topic", "topics", false, "kex.ui.a2ui.max-rows"));
        return Optional.of(new Presentation(components, model));
    }

    private Map<String, Object> row(JsonNode change) {
        String topic = textOr(change, "topic", "topic non précisé");
        String kind = textOr(change, "kind", "inconnu");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("topic", topic);
        row.put("href", links.topic(text(change, "topic")));
        row.put("kind", KINDS.getOrDefault(kind, kind));
        row.put("subject", topic.equals(text(change, "subject")) ? null : text(change, "subject"));
        row.put("before", text(change, "before"));
        row.put("after", text(change, "after"));
        row.put("observedAfter", instant(change.get("observedAfter")));
        row.put("observedBy", instant(change.get("observedBy")));
        return row;
    }

    private static Map<String, Object> topic(JsonNode observation) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("topic", textOr(observation, "topic", "topic non précisé"));
        row.put("since", instant(observation.get("observedSince")));
        row.put("readings", ToolResultFields.number(observation.get("readings")));
        return row;
    }
}
