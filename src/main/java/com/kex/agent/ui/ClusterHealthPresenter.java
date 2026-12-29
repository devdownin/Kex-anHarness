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
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/** La vue de {@code kex_cluster_health} : les brokers, et les partitions qui ne vont pas bien. */
@Component
public class ClusterHealthPresenter implements SurfacePresenter {

    static final String TOOL = "kex_cluster_health";

    private static final Map<String, String> TONES = Map.of("HEALTHY", "ok", "DEGRADED", "warning",
            "UNAVAILABLE", "danger", "UNKNOWN", "unknown");

    private static final Map<String, String> CHECKS = new LinkedHashMap<>();

    static {
        CHECKS.put("offlinePartitions", "Partitions hors ligne");
        CHECKS.put("partitionsBelowMinIsr", "Partitions sous le minimum de réplicas synchrones");
        CHECKS.put("underReplicatedPartitions", "Partitions sous-répliquées");
    }

    private static final List<Map<String, Object>> COLUMNS = List.of(
            column("check", "Contrôle", "text"),
            column("partitions", "Partitions", "measured"),
            column("topics", "Topics concernés", "text"));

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
        if (data == null || !data.isObject() || !data.has("brokersOnline")) return Optional.empty();
        String verdict = text(data, "verdict");
        Number examined = number(data.get("topicsExamined"));
        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "explanation", "brokers", "coverage", "checks")));
        ExplorerViews.header(components, model, "Santé du cluster Kafka",
                examined == null ? "" : examined + (examined.longValue() > 1 ? " topics examinés" : " topic examiné"),
                verdict, verdict == null ? "unknown" : TONES.getOrDefault(verdict, "unknown"));
        components.add(basic("explanation", "Text", "text", path("/explanation")));
        components.add(basic("brokers", "Row", "children", List.of("online", "expected", "controller")));
        components.add(kex("online", "MeasuredValue", "label", "Brokers en ligne", "value", path("/online")));
        components.add(kex("expected", "MeasuredValue", "label", "Brokers attendus", "value", path("/expected")));
        components.add(kex("controller", "MeasuredValue", "label", "Contrôleur (identifiant)", "value", path("/controller")));
        ExplorerViews.coverageBanner(components, model, result);
        components.add(kex("checks", "DataTable", "caption", "Partitions à surveiller", "rows", path("/checks"),
                "columns", COLUMNS));
        model.put("explanation", textOr(data, "explanation", ""));
        model.put("online", measured(data.get("brokersOnline")));
        model.put("expected", measured(data.get("brokersExpected")));
        model.put("controller", measured(data.get("controllerId")));
        List<Map<String, Object>> rows = new ArrayList<>();
        CHECKS.forEach((field, label) -> rows.add(check(label, data.path(field), limits.maxRows())));
        model.put("checks", rows);
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> check(String label, JsonNode check, int max) {
        List<String> topics = new ArrayList<>();
        check.path("topics").forEach(topic -> { if (topic.isTextual()) topics.add(topic.textValue()); });
        String names = String.join(", ", topics.subList(0, Math.min(max, topics.size())));
        boolean more = topics.size() > max || check.path("topicsTruncated").asBoolean(false);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("check", label);
        row.put("partitions", measured(check.get("partitions")));
        row.put("topics", names.isEmpty() ? null : more ? names + "… (liste incomplète)" : names);
        return row;
    }
}
