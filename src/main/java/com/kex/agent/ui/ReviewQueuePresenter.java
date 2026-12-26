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
import static com.kex.agent.ui.AuditFields.column;
import static com.kex.agent.ui.AuditFields.counted;
import static com.kex.agent.ui.AuditFields.severityTone;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * La file d'instruction d'un audit MyArchitec ({@code get_review_queue}) : ce qu'un humain doit trancher,
 * les exigences bloquantes d'abord. L'ordre est celui de l'outil.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>trancher — aucun bouton ne valide ni ne déroge : la décision passe par {@code apply_human_review}
 *       ou par le Studio de MyArchitec, jamais par un clic dans une vue ;</li>
 *   <li>faire passer une page pour la file entière — le total vient de l'outil, et la note dit ce qui
 *       n'est pas montré.</li>
 * </ul>
 */
@Component
public class ReviewQueuePresenter implements SurfacePresenter {

    static final String TOOL = "get_review_queue";

    private static final Map<String, String> STATUSES = Map.of("not_verifiable", "non vérifiable",
            "partially_compliant", "partiellement conforme", "non_compliant", "non conforme",
            "compliant", "conforme", "not_applicable", "non applicable");

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return arguments == null ? List.of()
                : List.of(new SurfaceAction(SurfaceAction.REFRESH, "Rafraîchir", TOOL, arguments));
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        if (result == null || !result.path("items").isArray() || !result.path("summary").isObject()) return Optional.empty();
        JsonNode summary = result.get("summary");
        Map<String, Object> model = new LinkedHashMap<>();
        String verdict = textOr(summary, "cat_verdict", "verdict non rendu");
        model.put("verdict", verdict);
        model.put("verdictTone", AuditSummaryPresenter.verdictTone(verdict));
        model.put("score", textOr(summary, "score_label", "Score non rendu par l'outil") + ".");
        model.put("total", counted(summary.get("queue_total")));
        model.put("done", counted(summary.get("queue_done")));
        model.put("undecided", counted(summary.get("cat_not_verifiable")));

        List<Map<String, Object>> items = new ArrayList<>();
        result.get("items").forEach(item -> {
            if (!item.isObject() || items.size() >= limits.maxRows()) return;
            Map<String, Object> row = new LinkedHashMap<>();
            String severity = textOr(item, "severity", "UNKNOWN");
            row.put("id", textOr(item, "id", "—"));
            row.put("title", textOr(item, "title", "—"));
            row.put("severity", severity);
            row.put("tone", severityTone(severity));
            row.put("blocking", "blocking_cat".equals(text(item, "gate")) ? "oui" : "non");
            row.put("status", status(item));
            row.put("review", item.path("done").asBoolean(false) ? "tranché" : "à trancher");
            items.add(row);
        });
        model.put("items", items);
        long total = summary.path("queue_total").asLong(result.get("items").size());
        model.put("itemsNote", total == 0 ? "Rien n'attend de décision humaine."
                : total > items.size() ? items.size() + " élément(s) affiché(s) sur " + total + "." : "");
        model.put("how", "Pour trancher : le Studio d'Argos Architect, ou la fiche de revue (export_review_sheet) puis son "
                + "application (apply_human_review), qu'un humain approuve.");

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "score", "counts", "items", "how")));
        components.add(basic("header", "Row", "children", List.of("title", "verdict"), "align", "center"));
        components.add(kex("title", "Title", "text", "Décisions attendues sur l'audit"));
        components.add(kex("verdict", "StatusBadge", "text", path("/verdict"), "tone", path("/verdictTone")));
        components.add(basic("score", "Text", "text", path("/score"), "variant", "caption"));
        components.add(basic("counts", "Row", "children", List.of("total", "done", "undecided")));
        components.add(kex("total", "MeasuredValue", "label", "Dans la file", "value", path("/total")));
        components.add(kex("done", "MeasuredValue", "label", "Déjà tranchés", "value", path("/done")));
        components.add(kex("undecided", "MeasuredValue", "label", "Bloquantes non vérifiables", "value", path("/undecided")));
        components.add(kex("items", "DataTable", "caption", "À trancher, dans l'ordre", "rows", path("/items"),
                "note", path("/itemsNote"), "columns", List.of(column("id", "Référence", "text"),
                        column("title", "Exigence ou constat", "text"),
                        Map.of("key", "severity", "label", "Sévérité", "kind", "badge", "toneKey", "tone"),
                        column("blocking", "Bloquante", "text"), column("status", "Statut", "text"),
                        column("review", "Revue", "text"))));
        components.add(basic("how", "Text", "text", path("/how"), "variant", "caption"));
        return Optional.of(new Presentation(components, model));
    }

    /** Un constat n'a pas de statut de conformité : il est « constat automatique », pas « inconnu ». */
    private static String status(JsonNode item) {
        String status = text(item, "status");
        if (status != null) return STATUSES.getOrDefault(status, status);
        return "finding".equals(text(item, "kind")) ? "constat automatique" : "non rendu";
    }
}
