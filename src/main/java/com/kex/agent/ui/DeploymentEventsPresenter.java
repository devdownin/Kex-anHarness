// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.Collections;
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
import static com.kex.agent.ui.ExplorerViews.column;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.instant;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/** La vue de {@code kex_deployment_events} : ce qui a été mis en ligne, le plus récent d'abord. */
@Component
public class DeploymentEventsPresenter implements SurfacePresenter {

    static final String TOOL = "kex_deployment_events";

    /** Le statut est un texte libre de la CI de chacun : hors de ces mots courants, le ton reste neutre. */
    private static final Set<String> SUCCESS = Set.of("SUCCEEDED", "SUCCESS", "SUCCESSFUL", "DEPLOYED", "COMPLETED");
    private static final Set<String> FAILURE = Set.of("FAILED", "FAILURE", "ERROR");

    private static final List<Map<String, Object>> COLUMNS = List.of(
            Map.of("key", "at", "label", "Quand", "kind", "measured", "format", "timestamp"),
            column("service", "Service", "text"),
            column("version", "Version", "text"),
            Map.of("key", "status", "label", "Statut", "kind", "badge", "toneKey", "tone"),
            column("environment", "Environnement", "text"),
            column("commit", "Commit", "text"),
            column("actor", "Par", "text"),
            column("note", "Remarque", "text"));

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
        if (data == null || !data.path("events").isArray()) return Optional.empty();
        String status = text(data, "status");
        boolean read = "READ".equals(status);
        List<JsonNode> events = ExplorerViews.objects(data.get("events"));
        Collections.reverse(events);
        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "coverage", "events", "facts")));
        ExplorerViews.header(components, model, "Déploiements", textOr(data, "source", ""),
                read ? "SOURCE LUE" : "SOURCE ABSENTE", read ? "info" : "unknown");
        ExplorerViews.coverageBanner(components, model, result);
        components.add(kex("events", "DataTable", "caption", "Mises en ligne", "rows", path("/events"),
                "note", path("/eventsNote"), "columns", COLUMNS));
        components.add(basic("facts", "Text", "text", path("/facts"), "variant", "caption"));
        List<Map<String, Object>> rows = events.stream().limit(limits.maxRows()).map(DeploymentEventsPresenter::row).toList();
        model.put("events", rows);
        model.put("eventsNote", !events.isEmpty()
                ? hidden(events.size() - rows.size(), "déploiement", "déploiements", false, "kex.ui.a2ui.max-rows")
                : !read ? "Aucune source de déploiements lisible : ils sont inconnus, pas absents."
                : "EXHAUSTED".equals(text(result.get("coverage"), "stopReason")) ? "Aucun déploiement sur la période."
                : "Aucun déploiement trouvé dans ce qui a été lu : ce n'est pas une preuve.");
        Number unreadable = number(data.get("recordsUnreadable"));
        model.put("facts", unreadable == null || unreadable.longValue() == 0 ? ""
                : unreadable + (unreadable.longValue() > 1 ? " événements illisibles" : " événement illisible"));
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> row(JsonNode event) {
        String status = text(event, "status");
        String key = status == null ? "" : status.toUpperCase(java.util.Locale.ROOT);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("at", instant(event.get("at")));
        row.put("service", textOr(event, "service", "service non précisé"));
        row.put("version", text(event, "version"));
        row.put("status", status == null ? "non précisé" : status);
        row.put("tone", SUCCESS.contains(key) ? "ok" : FAILURE.contains(key) ? "danger" : "info");
        row.put("environment", text(event, "environment"));
        row.put("commit", text(event, "commit"));
        row.put("actor", text(event, "actor"));
        // L'heure du message n'est pas celle du déploiement : la vue ne les confond pas.
        String dated = "RECORD".equals(text(event, "timeSource")) ? "Daté par sa publication dans Kafka. " : "";
        String note = (dated + textOr(event, "description", "")).trim();
        row.put("note", note.isEmpty() ? null : note);
        return row;
    }
}
