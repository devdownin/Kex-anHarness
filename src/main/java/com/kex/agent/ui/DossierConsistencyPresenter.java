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
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Le contrôle des contradictions entre livrables MyArchitec ({@code validate_dossier_consistency}).
 *
 * <p>Ce que la vue s'interdit : lire un contrôle non fait comme un contrôle réussi. L'outil rend
 * {@code valid: true} même quand il n'avait aucun document à comparer ; la pastille dit alors « rien n'a
 * été contrôlé ».
 */
@Component
public class DossierConsistencyPresenter implements SurfacePresenter {

    static final String TOOL = "validate_dossier_consistency";

    private static final Map<String, String> CHECKS = Map.of(
            "api_vs_code", "API décrites et code", "c4_vs_code", "Diagrammes C4 et code",
            "req_and_rules_vs_evidence", "Exigences, règles et preuves",
            "word_html_json_alignment", "Word, HTML et JSON",
            "version_diff_reproducibility", "Écart avec la version précédente",
            "facts_between_deliverables", "Mêmes faits dans chaque document");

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
        if (result == null || !result.path("valid").isBoolean() || !result.path("checks").isObject()) return Optional.empty();
        List<Map<String, Object>> checks = new ArrayList<>();
        int[] made = {0};
        result.get("checks").properties().forEach(entry -> {
            String status = textOr(entry.getValue(), "status", "UNKNOWN");
            if ("passed".equals(status) || "failed".equals(status)) made[0]++;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("check", CHECKS.getOrDefault(entry.getKey(), entry.getKey()));
            row.put("status", switch (status) {
                case "passed" -> "réussi";
                case "failed" -> "en échec";
                case "skipped" -> "non fait";
                default -> status;
            });
            row.put("tone", switch (status) {
                case "passed" -> "ok";
                case "failed" -> "danger";
                default -> "unknown";
            });
            row.put("checked", "skipped".equals(status)
                    ? Map.of("measured", false, "reason", "documents absents")
                    : AuditFields.counted(entry.getValue().get("checked")));
            checks.add(row);
        });
        boolean valid = result.get("valid").booleanValue();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("verdict", !valid ? "contradictions relevées" : made[0] == 0 ? "rien n'a été contrôlé"
                : "aucune contradiction relevée");
        model.put("verdictTone", !valid ? "danger" : made[0] == 0 ? "unknown" : "ok");
        model.put("checks", checks);
        List<Map<String, Object>> issues = new ArrayList<>();
        issues(issues, result.get("errors"), "erreur", "danger", limits.maxRows());
        issues(issues, result.get("warnings"), "réserve", "warning", limits.maxRows());
        int total = strings(result.get("errors")).size() + strings(result.get("warnings")).size();
        model.put("issues", issues);
        model.put("issuesNote", total == 0 ? "Aucun écart dans les contrôles faits."
                : hidden(total - issues.size(), "écart", "écarts", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "issues", "checks")));
        components.add(basic("header", "Row", "children", List.of("title", "verdict"), "align", "center"));
        components.add(kex("title", "Title", "text", "Cohérence entre les documents"));
        components.add(kex("verdict", "StatusBadge", "text", path("/verdict"), "tone", path("/verdictTone")));
        components.add(kex("issues", "DataTable", "caption", "Écarts", "rows", path("/issues"),
                "note", path("/issuesNote"), "columns", List.of(
                        Map.of("key", "kind", "label", "Nature", "kind", "badge", "toneKey", "tone"),
                        column("message", "Écart", "text"))));
        components.add(kex("checks", "DataTable", "caption", "Contrôles", "rows", path("/checks"), "columns", List.of(
                column("check", "Contrôle", "text"),
                Map.of("key", "status", "label", "Résultat", "kind", "badge", "toneKey", "tone"),
                Map.of("key", "checked", "label", "Éléments comparés", "kind", "measured"))));
        return Optional.of(new Presentation(components, model));
    }

    private static void issues(List<Map<String, Object>> rows, JsonNode messages, String kind, String tone, int max) {
        strings(messages).forEach(message -> {
            if (rows.size() < max) rows.add(Map.of("kind", kind, "tone", tone, "message", message));
        });
    }
}
