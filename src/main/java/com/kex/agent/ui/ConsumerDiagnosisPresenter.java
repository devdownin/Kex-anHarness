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
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/** La vue de {@code kex_diagnose_consumer} : un groupe, un topic, et ce qui le retient. */
@Component
public class ConsumerDiagnosisPresenter implements SurfacePresenter {

    static final String TOOL = "kex_diagnose_consumer";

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
        if (data == null || !data.isObject() || text(data, "groupId") == null || !data.has("recordLag")) {
            return Optional.empty();
        }
        String verdict = text(data, "verdict");
        Map<String, Object> model = new LinkedHashMap<>();
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "diagnosis", "measures", "commits", "coverage")));
        ExplorerViews.header(components, model, "Diagnostic d'un consommateur",
                text(data, "groupId") + " sur " + textOr(data, "topic", "un topic non précisé"), verdict,
                ConsumerLagPresenter.tone(verdict));
        components.add(basic("diagnosis", "Text", "text", path("/diagnosis")));
        components.add(basic("measures", "Row", "children", List.of("lag", "age", "members")));
        components.add(kex("lag", "MeasuredValue", "label", "Retard", "value", path("/recordLag"), "unit", "messages"));
        components.add(kex("age", "MeasuredValue", "label", "Âge du plus ancien message en attente",
                "value", path("/lagMs"), "format", "duration"));
        components.add(kex("members", "MeasuredValue", "label", "Membres affectés à ce topic", "value", path("/members")));
        components.add(basic("commits", "Text", "text", path("/commits"), "variant", "caption"));
        ExplorerViews.coverageBanner(components, model, result);
        model.put("diagnosis", textOr(data, "diagnosis", ""));
        model.put("recordLag", measured(data.get("recordLag")));
        model.put("lagMs", measured(data.get("lagMs")));
        model.put("members", measured(data.get("assignedMembers")));
        model.put("commits", commits(data));
        return Optional.of(new Presentation(components, model));
    }

    private static String commits(JsonNode data) {
        List<String> facts = new ArrayList<>();
        if (text(data, "state") != null) facts.add("État du groupe : " + text(data, "state"));
        Number without = number(data.get("partitionsWithoutCommit"));
        if (without != null && without.longValue() > 0) {
            facts.add(without + (without.longValue() > 1 ? " partitions" : " partition") + " sans offset validé");
        }
        return String.join(" · ", facts);
    }
}
