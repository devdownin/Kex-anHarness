// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;

/**
 * Les lectures communes aux vues des outils MyArchitec. Une seule copie, pour qu'une sévérité ait la
 * même couleur dans la synthèse et dans la comparaison, et qu'une couverture absente reste « non
 * mesurée » dans les deux vues qui montrent les points chauds.
 */
final class AuditFields {

    /** Le mot reste celui de l'outil ; seule la couleur s'en déduit. */
    static final List<String> SEVERITIES = List.of("critical", "high", "medium", "low", "info");

    private static final Map<String, String> SEVERITY_TONES = Map.of(
            "critical", "danger", "high", "danger", "medium", "warning", "low", "info", "info", "info");

    private AuditFields() { }

    static String severityTone(String severity) {
        return severity == null ? "unknown" : SEVERITY_TONES.getOrDefault(severity, "unknown");
    }

    /** Le comptage par sévérité, dans l'ordre de gravité ; une sévérité absente n'est pas zéro. */
    static List<Map<String, Object>> severityRows(JsonNode counts) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String severity : SEVERITIES) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("severity", severity);
            row.put("tone", severityTone(severity));
            row.put("count", counted(counts == null ? null : counts.get(severity)));
            rows.add(row);
        }
        return rows;
    }

    /** Un compte que l'outil a rendu, sinon non mesuré : l'absence d'une clé ne dit pas « aucun ». */
    static Map<String, Object> counted(JsonNode node) {
        return node != null && node.isNumber() ? Map.of("measured", true, "value", node.numberValue())
                : Map.of("measured", false, "reason", "absent du résultat de l'outil");
    }

    /** D'où vient l'analyse : dépôt, branche, commit abrégé — ou l'empreinte d'un dossier sans Git. */
    static String source(JsonNode source) {
        if (source == null || !source.isObject()) return "Source de l'analyse non précisée par l'outil.";
        List<String> parts = new ArrayList<>();
        String location = text(source, "location");
        parts.add(location == null ? "dépôt non précisé" : location);
        String branch = text(source, "branch");
        if (branch != null) parts.add("branche " + branch);
        String commit = text(source, "commit");
        String digest = text(source, "directory_sha256");
        if (commit != null) parts.add("commit " + abbreviated(commit));
        else if (digest != null) parts.add("empreinte " + abbreviated(digest));
        else parts.add("version non identifiée");
        return "Analysé : " + String.join(" · ", parts) + ".";
    }

    static String abbreviated(String id) {
        return id == null ? "inconnu" : id.length() > 12 ? id.substring(0, 12) : id;
    }

    static List<String> strings(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node != null && node.isArray()) {
            node.forEach(value -> { if (value.isTextual() && !value.textValue().isBlank()) values.add(value.textValue()); });
        }
        return values;
    }

    /** Une phrase par réserve de l'outil, sous un même intitulé ; rien si l'outil n'en a pas. */
    static String reserves(String heading, List<String> items) {
        if (items.isEmpty()) return "";
        // Les phrases de l'outil finissent souvent par un point : il n'en faut qu'un en tout.
        List<String> trimmed = items.stream().map(item -> item.strip().replaceAll("[.;\\s]+$", "")).toList();
        return heading + " : " + String.join(" ; ", trimmed) + ".";
    }

    /**
     * Un point chaud de dette. La couverture n'est mesurée que si un rapport a été lu : son absence
     * n'est pas 0 %, et un fichier très modifié sans couverture n'est pas « sans tests ».
     */
    static Map<String, Object> hotspot(JsonNode item) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("path", ToolResultFields.textOr(item, "path", "fichier non précisé"));
        row.put("score", number(item.get("debt_risk_score")));
        row.put("complexity", number(item.get("max_complexity")));
        row.put("lines", number(item.get("lines")));
        row.put("touches", number(item.get("git_touches")));
        row.put("alerts", number(item.get("total_alerts")));
        JsonNode coverage = item.get("line_coverage_pct");
        row.put("coverage", coverage != null && coverage.isNumber()
                ? Map.of("measured", true, "value", coverage.numberValue())
                : Map.of("measured", false, "reason", "aucun rapport de couverture lu pour ce fichier"));
        row.put("rationale", ToolResultFields.textOr(item, "rationale", ""));
        return row;
    }

    static List<Map<String, Object>> hotspotColumns() {
        return List.of(
                column("path", "Fichier", "text"),
                column("score", "Risque (0–100)", "number"),
                column("complexity", "Complexité max.", "number"),
                column("lines", "Lignes", "number"),
                column("touches", "Modifications Git", "number"),
                column("alerts", "Alertes", "number"),
                Map.of("key", "coverage", "label", "Couverture", "kind", "measured", "unit", "%"),
                column("rationale", "Pourquoi", "text"));
    }

    /** Les colonnes d'un tableau de livrables : le libellé ouvre le fichier quand un lien existe. */
    static List<Map<String, Object>> fileColumns() {
        return List.of(
                Map.of("key", "label", "label", "Livrable", "kind", "link", "hrefKey", "href"),
                column("file", "Fichier", "text"),
                column("access", "Accès", "text"));
    }

    static Map<String, Object> column(String key, String label, String kind) {
        return Map.of("key", key, "label", label, "kind", kind);
    }
}
