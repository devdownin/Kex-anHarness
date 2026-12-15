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
import static com.kex.agent.ui.AuditFields.abbreviated;
import static com.kex.agent.ui.AuditFields.column;
import static com.kex.agent.ui.AuditFields.counted;
import static com.kex.agent.ui.AuditFields.reserves;
import static com.kex.agent.ui.AuditFields.severityTone;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Deux audits MyArchitec côte à côte ({@code compare_audits}) : ce qui est apparu, ce qui a été
 * résolu, ce qui persiste, et les exigences qui ont bougé. C'est la seule vue qui liste les constats
 * un par un : aucun autre outil de MyArchitec ne les rend.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>présenter deux audits non comparables (référentiel, périmètre) comme une évolution — le
 *       badge le dit et les raisons de l'outil suivent ;</li>
 *   <li>calculer elle-même un écart — les deltas sont ceux de l'outil ;</li>
 *   <li>noyer un constat nouveau parmi les persistants — les nouveaux viennent d'abord.</li>
 * </ul>
 */
@Component
public class AuditComparisonPresenter implements SurfacePresenter {

    static final String TOOL = "compare_audits";

    /** L'ordre de lecture d'une revue : ce qui est nouveau, puis ce qui reste, puis ce qui est réglé. */
    private static final List<String[]> FINDING_STATES = List.of(
            new String[] {"new", "Nouveau", "danger"},
            new String[] {"persisting", "Persistant", "warning"},
            new String[] {"waived_or_contested", "Dérogé ou contesté", "info"},
            new String[] {"resolved", "Résolu", "ok"});

    private static final List<String[]> REQUIREMENT_STATES = List.of(
            new String[] {"regressed", "Régressée"},
            new String[] {"improved", "Améliorée"},
            new String[] {"status_changed_non_comparable", "Statut changé, non comparable"},
            new String[] {"added", "Ajoutée au référentiel"},
            new String[] {"removed", "Retirée du référentiel"});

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
        if (result == null || !result.path("findings_diff").isObject() || !result.path("maturity_delta").isObject()) {
            return Optional.empty();
        }
        boolean comparable = result.path("comparable").asBoolean(false);
        JsonNode delta = result.get("maturity_delta");

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("versions", "De " + version(result.get("baseline")) + " à " + version(result.get("current")) + ".");
        model.put("comparable", comparable ? "comparables" : "NON comparables");
        model.put("comparableTone", comparable ? "ok" : "danger");
        model.put("reserves", reserves(comparable ? "Réserves de l'outil" : "Pourquoi ces audits ne se comparent pas",
                strings(result.get("comparability_warnings"))));
        model.put("baselineScore", counted(delta.get("baseline_score")));
        model.put("currentScore", counted(delta.get("current_score")));
        model.put("scoreDelta", counted(delta.get("score_delta")));
        model.put("levels", "Niveau : " + textOr(delta, "baseline_level", "inconnu") + " → "
                + textOr(delta, "current_level", "inconnu") + ".");

        List<Map<String, Object>> findings = new ArrayList<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        int total = 0;
        for (String[] state : FINDING_STATES) {
            JsonNode items = result.get("findings_diff").path(state[0]);
            counts.put(state[1], items.size());
            total += items.size();
            for (JsonNode item : items) {
                if (findings.size() >= limits.maxRows() || !item.isObject()) continue;
                String severity = text(item, "severity");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("state", state[1]);
                row.put("stateTone", state[2]);
                row.put("severity", severity == null ? "UNKNOWN" : severity);
                row.put("severityTone", severityTone(severity));
                row.put("id", textOr(item, "finding_id", "—"));
                row.put("title", textOr(item, "title", "constat sans titre"));
                findings.add(row);
            }
        }
        model.put("findingsSummary", findingsSummary(counts));
        model.put("findings", findings);
        model.put("findingsNote", total == 0 ? "Aucun constat dans l'un ni l'autre audit."
                : hidden(total - findings.size(), "constat", "constats", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> requirements = new ArrayList<>();
        int moved = 0;
        for (String[] state : REQUIREMENT_STATES) {
            JsonNode items = result.path("requirements_diff").path(state[0]);
            moved += items.size();
            for (JsonNode item : items) {
                if (requirements.size() >= limits.maxRows() || !item.isObject()) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("change", state[1]);
                row.put("id", textOr(item, "req_id", "—"));
                row.put("before", textOr(item, "baseline_status", textOr(item, "status", "—")));
                row.put("after", textOr(item, "current_status", textOr(item, "status", "—")));
                requirements.add(row);
            }
        }
        int unchanged = result.path("requirements_diff").path("unchanged").size();
        model.put("requirements", requirements);
        model.put("requirementsNote", moved == 0
                ? "Aucune exigence n'a changé de statut (" + unchanged + " inchangée(s))."
                : unchanged + " exigence(s) inchangée(s), non listées. "
                        + hidden(moved - requirements.size(), "exigence", "exigences", true, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "versions", "reserves", "scores", "levels",
                "findings_summary", "findings", "requirements")));
        components.add(basic("header", "Row", "children", List.of("title", "comparable"), "align", "center"));
        components.add(kex("title", "Title", "text", "Évolution entre deux audits"));
        components.add(kex("comparable", "StatusBadge", "text", path("/comparable"), "tone", path("/comparableTone")));
        components.add(basic("versions", "Text", "text", path("/versions"), "variant", "caption"));
        components.add(basic("reserves", "Text", "text", path("/reserves")));
        components.add(basic("scores", "Row", "children", List.of("baseline_score", "current_score", "score_delta")));
        components.add(kex("baseline_score", "MeasuredValue", "label", "Maturité avant", "value", path("/baselineScore"),
                "unit", "sur 100"));
        components.add(kex("current_score", "MeasuredValue", "label", "Maturité après", "value", path("/currentScore"),
                "unit", "sur 100"));
        components.add(kex("score_delta", "MeasuredValue", "label", "Écart rendu par l'outil", "value", path("/scoreDelta"),
                "unit", "points"));
        components.add(basic("levels", "Text", "text", path("/levels"), "variant", "caption"));
        components.add(basic("findings_summary", "Text", "text", path("/findingsSummary")));
        components.add(kex("findings", "DataTable", "caption", "Constats", "rows", path("/findings"),
                "note", path("/findingsNote"), "columns", List.of(
                        Map.of("key", "state", "label", "Évolution", "kind", "badge", "toneKey", "stateTone"),
                        Map.of("key", "severity", "label", "Sévérité", "kind", "badge", "toneKey", "severityTone"),
                        column("id", "Constat", "text"), column("title", "Intitulé", "text"))));
        components.add(kex("requirements", "DataTable", "caption", "Exigences qui ont changé", "rows", path("/requirements"),
                "note", path("/requirementsNote"), "columns", List.of(
                        column("change", "Changement", "text"), column("id", "Exigence", "text"),
                        column("before", "Avant", "text"), column("after", "Après", "text"))));
        return Optional.of(new Presentation(components, model));
    }

    private static String version(JsonNode audit) {
        if (audit == null || !audit.isObject()) return "un audit non identifié";
        String date = textOr(audit, "audit_date", "date inconnue");
        String commit = text(audit, "commit");
        return "l'audit du " + date + (commit == null ? "" : " (commit " + abbreviated(commit) + ")");
    }

    private static String findingsSummary(Map<String, Integer> counts) {
        List<String> parts = new ArrayList<>();
        counts.forEach((state, count) -> parts.add(state + " : " + count));
        return "Constats — " + String.join(" · ", parts) + ".";
    }
}
