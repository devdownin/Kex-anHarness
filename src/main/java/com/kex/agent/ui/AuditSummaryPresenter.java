// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
import static com.kex.agent.ui.AuditFields.severityRows;
import static com.kex.agent.ui.AuditFields.severityTone;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * L'état d'un audit MyArchitec déjà produit ({@code get_audit_summary}) : le verdict Go/No-Go, le score,
 * les risques principaux. C'est la question « où en est cet audit ? », sans relancer l'analyse.
 *
 * <p>Ce que la vue s'interdit : montrer un score que l'outil dit non significatif. {@code overall_maturity}
 * porte un chiffre même quand presque rien n'est évalué ; seul {@code score} dit s'il se lit. Un serveur
 * plus ancien, qui ne rend pas {@code score}, donne un chiffre dit indicatif.
 */
@Component
public class AuditSummaryPresenter implements SurfacePresenter {

    static final String TOOL = "get_audit_summary";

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
        if (result == null || text(result, "cat_verdict") == null) return Optional.empty();
        Map<String, Object> model = new LinkedHashMap<>();
        String verdict = text(result, "cat_verdict");
        model.put("verdict", verdict);
        model.put("verdictTone", verdictTone(verdict));
        model.put("audit", textOr(result, "project", "projet non précisé") + " · audit du "
                + textOr(result, "audit_date", "date non précisée") + " · commit " + abbreviated(text(result, "commit")) + ".");
        model.put("score", score(result));
        model.put("evaluated", counted(result.path("compliance_stats").get("evaluable")));
        model.put("total", counted(result.path("compliance_stats").get("total")));
        model.put("blocking", counted(result.get("cat_blocking_count")));
        model.put("severities", severityRows(result.get("findings_by_severity")));
        model.put("reserves", reserves("Limites de l'audit", strings(result.get("limitations"))));

        List<Map<String, Object>> risks = new ArrayList<>();
        result.path("top_risks").forEach(risk -> {
            if (!risk.isObject() || risks.size() >= limits.maxRows()) return;
            Map<String, Object> row = new LinkedHashMap<>();
            String level = textOr(risk, "level", "UNKNOWN");
            row.put("level", level);
            row.put("tone", severityTone(level));
            row.put("description", textOr(risk, "description", "—"));
            row.put("findings", String.join(", ", strings(risk.get("related_findings"))));
            row.put("origin", "deterministic".equals(text(risk, "origin")) ? "proposé par l'outil" : "saisi par l'auditeur");
            risks.add(row);
        });
        model.put("risks", risks);
        model.put("risksNote", risks.isEmpty() ? "Aucun risque enregistré dans cet audit." : hidden(
                result.path("top_risks").size() - risks.size(), "risque", "risques", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "audit", "measures", "reserves", "risks", "severities")));
        components.add(basic("header", "Row", "children", List.of("title", "verdict"), "align", "center"));
        components.add(kex("title", "Title", "text", "État de l'audit"));
        components.add(kex("verdict", "StatusBadge", "text", path("/verdict"), "tone", path("/verdictTone")));
        components.add(basic("audit", "Text", "text", path("/audit"), "variant", "caption"));
        components.add(basic("measures", "Row", "children", List.of("score", "evaluated", "total", "blocking")));
        components.add(kex("score", "MeasuredValue", "label", "Maturité", "value", path("/score"), "unit", "sur 100"));
        components.add(kex("evaluated", "MeasuredValue", "label", "Exigences évaluées", "value", path("/evaluated")));
        components.add(kex("total", "MeasuredValue", "label", "Exigences du référentiel", "value", path("/total")));
        components.add(kex("blocking", "MeasuredValue", "label", "Exigences bloquantes (Go/No-Go)", "value", path("/blocking")));
        components.add(basic("reserves", "Text", "text", path("/reserves")));
        components.add(kex("risks", "DataTable", "caption", "Risques principaux", "rows", path("/risks"),
                "note", path("/risksNote"), "columns", List.of(
                        Map.of("key", "level", "label", "Niveau", "kind", "badge", "toneKey", "tone"),
                        column("description", "Risque", "text"), column("findings", "Constats", "text"),
                        column("origin", "Origine", "text"))));
        components.add(kex("severities", "DataTable", "caption", "Constats par sévérité", "rows", path("/severities"),
                "columns", List.of(
                        Map.of("key", "severity", "label", "Sévérité", "kind", "badge", "toneKey", "tone"),
                        Map.of("key", "count", "label", "Constats", "kind", "measured"))));
        return Optional.of(new Presentation(components, model));
    }

    /** « NO GO » contient « GO » : l'ordre des tests compte, et un mot inconnu n'est jamais vert. */
    static String verdictTone(String verdict) {
        String word = verdict == null ? "" : verdict.toUpperCase(Locale.ROOT);
        if (word.contains("NON STATUABLE")) return "unknown";
        if (word.contains("NO GO") || word.contains("NO-GO")) return "danger";
        if (word.contains("SOUS RÉSERVE") || word.contains("RÉSERVE")) return "warning";
        return word.startsWith("GO") ? "ok" : "unknown";
    }

    private static Map<String, Object> score(JsonNode result) {
        if ("N/S".equals(text(result, "score"))) {
            return Map.of("measured", false, "reason", textOr(result, "score_label", "score non significatif"));
        }
        return counted(result.path("overall_maturity").get("score_0_100"));
    }
}
