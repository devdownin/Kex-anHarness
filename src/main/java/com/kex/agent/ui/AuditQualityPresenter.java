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
import static com.kex.agent.ui.AuditFields.reserves;
import static com.kex.agent.ui.AuditFields.severityRows;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.text;

/**
 * La synthèse d'un audit MyArchitec, telle que {@code validate_audit_results} la recalcule : verdict
 * du contrôle qualité, maturité, conformité au référentiel, constats par sévérité.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>lire un « non vérifiable » comme une conformité ou une non-conformité — il a sa ligne et son
 *       taux, à côté du score ;</li>
 *   <li>présenter un score indicatif comme une mesure ferme — le libellé le dit, et les réserves de
 *       l'outil (« score non significatif ») passent avant les chiffres ;</li>
 *   <li>compter une valeur absente comme zéro.</li>
 * </ul>
 */
@Component
public class AuditQualityPresenter implements SurfacePresenter {

    static final String TOOL = "validate_audit_results";

    /** Ce que chaque statut veut dire, dans l'ordre où un architecte les lit. */
    private static final List<String[]> STATUSES = List.of(
            new String[] {"compliant", "Conforme"},
            new String[] {"partially_compliant", "Partiellement conforme"},
            new String[] {"non_compliant", "Non conforme"},
            new String[] {"not_verifiable", "Non vérifiable : rien n'a permis de trancher"},
            new String[] {"not_applicable", "Non applicable"});

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        if (result == null || !result.path("valid").isBoolean()) return Optional.empty();
        boolean valid = result.get("valid").booleanValue();
        JsonNode summary = result.path("recalculated_summary");
        JsonNode maturity = summary.path("overall_maturity");
        boolean indicative = !maturity.path("is_indicative").isBoolean() || maturity.get("is_indicative").booleanValue();

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("verdict", valid ? "QA conforme" : "QA non conforme");
        model.put("verdictTone", valid ? "ok" : "danger");
        model.put("reserves", reserves("Réserves de l'outil", strings(result.get("warnings"))));
        model.put("score", counted(maturity.get("score_0_100")));
        model.put("scoreLabel", indicative ? "Maturité (indicative)" : "Maturité");
        String level = text(maturity, "level");
        model.put("level", level == null ? "UNKNOWN" : level);
        model.put("method", method(maturity));
        model.put("notVerifiable", percent(summary.get("not_verifiable_rate")));
        JsonNode stats = summary.path("compliance_stats");
        model.put("compliance", compliance(stats));
        model.put("complianceNote", complianceNote(stats));
        model.put("severities", severityRows(summary.get("findings_by_severity")));
        model.put("checks", checks(result.path("checked_counts")));
        List<Map<String, Object>> errors = new ArrayList<>();
        result.path("errors").forEach(error -> {
            if (errors.size() >= limits.maxRows()) return;
            errors.add(Map.of("message", error.isTextual() ? error.textValue() : error.toString()));
        });
        model.put("errors", errors);
        int errorCount = result.path("errors").size();
        model.put("errorsNote", errorCount == 0 ? "Aucune erreur bloquante relevée par le contrôle qualité."
                : ToolResultFields.hidden(errorCount - errors.size(), "erreur", "erreurs", true, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "reserves", "measures", "method", "compliance", "severities", "checks", "errors")));
        components.add(basic("header", "Row", "children", List.of("title", "verdict"), "align", "center"));
        components.add(kex("title", "Title", "text", "Synthèse de l'audit d'architecture"));
        components.add(kex("verdict", "StatusBadge", "text", path("/verdict"), "tone", path("/verdictTone")));
        components.add(basic("reserves", "Text", "text", path("/reserves")));
        components.add(basic("measures", "Row", "children", List.of("score", "level", "not_verifiable")));
        components.add(kex("score", "MeasuredValue", "label", path("/scoreLabel"), "value", path("/score"), "unit", "sur 100"));
        components.add(kex("level", "StatusBadge", "text", path("/level"), "tone", "info"));
        components.add(kex("not_verifiable", "MeasuredValue", "label", "Exigences non vérifiables",
                "value", path("/notVerifiable"), "unit", "%"));
        components.add(basic("method", "Text", "text", path("/method"), "variant", "caption"));
        components.add(kex("compliance", "DataTable", "caption", "Conformité au référentiel", "rows", path("/compliance"),
                "note", path("/complianceNote"), "columns", List.of(
                        column("status", "Statut", "text"),
                        Map.of("key", "count", "label", "Exigences", "kind", "measured"))));
        components.add(kex("severities", "DataTable", "caption", "Constats par sévérité", "rows", path("/severities"),
                "columns", List.of(
                        Map.of("key", "severity", "label", "Sévérité", "kind", "badge", "toneKey", "tone"),
                        Map.of("key", "count", "label", "Constats", "kind", "measured"))));
        components.add(kex("checks", "DataTable", "caption", "Ce que le contrôle qualité a relu", "rows", path("/checks"),
                "columns", List.of(column("item", "Élément", "text"),
                        Map.of("key", "count", "label", "Nombre", "kind", "measured"))));
        components.add(kex("errors", "DataTable", "caption", "Erreurs du contrôle qualité", "rows", path("/errors"),
                "note", path("/errorsNote"), "columns", List.of(column("message", "Erreur", "text"))));
        return Optional.of(new Presentation(components, model));
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        // Le contrôle peut réécrire la synthèse (rewrite_summary) : il n'est pas relancé d'un bouton.
        return List.of();
    }

    private static String method(JsonNode maturity) {
        List<String> parts = new ArrayList<>();
        String method = text(maturity, "method");
        if (method != null) parts.add("Méthode : " + method + ".");
        if (maturity.path("capped_by_critical_finding").asBoolean(false)) {
            parts.add("Score plafonné par un constat critique.");
        }
        return String.join(" ", parts);
    }

    /** Un taux de 0 à 1 en pourcentage, à une décimale ; absent, il n'est pas 0 %. */
    private static Map<String, Object> percent(JsonNode rate) {
        if (rate == null || !rate.isNumber() || !Double.isFinite(rate.doubleValue())) {
            return Map.of("measured", false, "reason", "taux absent du résultat de l'outil");
        }
        return Map.of("measured", true, "value", Math.round(rate.doubleValue() * 1000) / 10.0);
    }

    private static List<Map<String, Object>> compliance(JsonNode stats) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String[] status : STATUSES) {
            rows.add(Map.of("status", status[1], "count", counted(stats.get(status[0]))));
        }
        return rows;
    }

    private static String complianceNote(JsonNode stats) {
        JsonNode total = stats.get("total");
        JsonNode evaluable = stats.get("evaluable");
        if (total == null || !total.isNumber() || evaluable == null || !evaluable.isNumber()) {
            return "Nombre d'exigences évaluables non rendu par l'outil.";
        }
        return evaluable.intValue() + " exigence(s) évaluable(s) sur " + total.intValue()
                + " : le score ne porte que sur celles-là.";
    }

    private static List<Map<String, Object>> checks(JsonNode counts) {
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(Map.of("item", "Exigences", "count", counted(counts.get("requirements"))));
        rows.add(Map.of("item", "Constats", "count", counted(counts.get("findings"))));
        rows.add(Map.of("item", "Preuves vérifiées dans le code", "count", counted(counts.get("proofs_verified"))));
        rows.add(Map.of("item", "Risques", "count", counted(counts.get("risks"))));
        rows.add(Map.of("item", "Actions de remédiation", "count", counted(counts.get("remediation_actions"))));
        return rows;
    }
}
