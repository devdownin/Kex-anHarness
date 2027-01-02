// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.math.BigDecimal;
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
import static com.kex.agent.ui.AuditFields.column;
import static com.kex.agent.ui.AuditFields.counted;
import static com.kex.agent.ui.AuditFields.fileColumns;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Vue A2UI du diff d'architecture multi-artefacts ({@code diff_architecture_runs}, ARCH-DIFF) :
 * transition de verdict CAT, delta de maturité, KPI compacts (constats, API, topics, tables SQL,
 * graphe AKM v2, dérives d'ontologie), aperçu Mermaid diff visuel et lien signé vers
 * {@code arch-diff.html}.
 */
@Component
public class ArchDiffPresenter implements SurfacePresenter {

    static final String TOOL = "diff_architecture_runs";

    private static final Map<String, String> FORMATS = Map.of(
            "html", "Rapport HTML diff (arch-diff.html)",
            "md", "Rapport Markdown (arch-diff.md)",
            "json", "Données diff (arch-diff.json)",
            "mmd", "Diagramme Mermaid (arch-diff.mmd)");

    private final AuditReportLinks links;

    public ArchDiffPresenter(AuditReportLinks links) {
        this.links = links;
    }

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
        if (result == null || !result.path("summary").isObject()) {
            return Optional.empty();
        }
        JsonNode summary = result.get("summary");
        if (!summary.has("has_changes") && !summary.has("score_delta") && !summary.has("nodes_added")) {
            return Optional.empty();
        }

        Map<String, Object> model = new LinkedHashMap<>();
        String baselineVerdict = textOr(summary, "baseline_cat_verdict", "UNKNOWN");
        String currentVerdict = textOr(summary, "current_cat_verdict", "UNKNOWN");
        model.put("verdictTransition", baselineVerdict + " → " + currentVerdict);
        model.put("verdictTone", AuditSummaryPresenter.verdictTone(currentVerdict));

        JsonNode scoreDeltaNode = summary.get("score_delta");
        model.put("scoreDeltaBadge", formatDeltaBadge(scoreDeltaNode));
        model.put("scoreDeltaTone", deltaTone(scoreDeltaNode));
        model.put("scoreDelta", counted(scoreDeltaNode));

        String baselineDir = textOr(result, "baseline_dir", "référence inconnue");
        String currentDir = textOr(result, "current_dir", "état courant inconnu");
        model.put("scope", "De " + baselineDir + " à " + currentDir + comparedSources(result.path("sources_compared")));

        model.put("findingsNew", counted(summary.get("findings_new")));
        model.put("findingsResolved", counted(summary.get("findings_resolved")));
        model.put("endpointsDelta", deltaText(summary.get("endpoints_added"), summary.get("endpoints_removed")));
        model.put("topicsDelta", deltaText(summary.get("topics_added"), summary.get("topics_removed")));
        model.put("tablesChanged", counted(summary.get("tables_changed")));
        model.put("conceptDriftsNew", counted(summary.get("concept_drifts_new")));

        List<Map<String, Object>> deltas = new ArrayList<>();
        deltas.add(deltaRow("Constats d'audit", summary.get("findings_new"), summary.get("findings_resolved"), null));
        deltas.add(deltaRow("Endpoints API", summary.get("endpoints_added"), summary.get("endpoints_removed"), null));
        deltas.add(deltaRow("Topics / bus", summary.get("topics_added"), summary.get("topics_removed"), null));
        deltas.add(deltaRow("Tables SQL", null, null, summary.get("tables_changed")));
        deltas.add(deltaRow("Nœuds graphe AKM v2", summary.get("nodes_added"), summary.get("nodes_removed"),
                summary.get("nodes_modified")));
        deltas.add(deltaRow("Arêtes graphe AKM v2", summary.get("edges_added"), summary.get("edges_removed"), null));
        deltas.add(deltaRow("Concepts ontologie", summary.get("concepts_added"), null, null));
        deltas.add(deltaRow("Dérives SL-CONCEPT-DRIFT", summary.get("concept_drifts_new"),
                summary.get("concept_drifts_resolved"), null));
        model.put("deltas", deltas);
        model.put("deltasNote", summary.path("has_changes").asBoolean(true)
                ? "Écarts mesurés de façon déterministe par Argos Architect."
                : "Aucun changement détecté entre les deux analyses.");

        String mermaid = text(result, "mermaid");
        List<Map<String, Object>> files = new ArrayList<>();
        JsonNode outputFiles = result.path("output_files");
        for (String format : List.of("html", "md", "json", "mmd")) {
            if (text(outputFiles, format) != null) {
                files.add(links.row(FORMATS.get(format), text(outputFiles, format)));
            }
        }
        model.put("files", files);
        model.put("filesNote", files.isEmpty()
                ? "Aucun fichier écrit : l'outil a été appelé en lecture seule." : links.access());

        List<String> rootChildren = new ArrayList<>(List.of("header", "scope", "kpis", "deltas"));
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("header", "Row", "children", List.of("title", "verdict", "score_delta_badge"), "align", "center"));
        components.add(kex("title", "Title", "text", "Diff d'architecture (ARCH-DIFF)"));
        components.add(kex("verdict", "StatusBadge", "text", path("/verdictTransition"), "tone", path("/verdictTone")));
        components.add(kex("score_delta_badge", "StatusBadge", "text", path("/scoreDeltaBadge"), "tone", path("/scoreDeltaTone")));
        components.add(basic("scope", "Text", "text", path("/scope"), "variant", "caption"));
        components.add(basic("kpis", "Row", "children", List.of("kpi_score", "kpi_findings_new", "kpi_findings_resolved",
                "kpi_tables", "kpi_drifts")));
        components.add(kex("kpi_score", "MeasuredValue", "label", "Delta maturité", "value", path("/scoreDelta"), "unit", "pts"));
        components.add(kex("kpi_findings_new", "MeasuredValue", "label", "Nouveaux constats", "value", path("/findingsNew")));
        components.add(kex("kpi_findings_resolved", "MeasuredValue", "label", "Constats résolus", "value", path("/findingsResolved")));
        components.add(kex("kpi_tables", "MeasuredValue", "label", "Tables SQL modifiées", "value", path("/tablesChanged")));
        components.add(kex("kpi_drifts", "MeasuredValue", "label", "Nouvelles dérives", "value", path("/conceptDriftsNew")));
        components.add(kex("deltas", "DataTable", "caption", "Évolution par surface", "rows", path("/deltas"),
                "note", path("/deltasNote"), "columns", List.of(
                        column("surface", "Surface", "text"),
                        column("added", "Ajoutés / Nouveaux", "measured"),
                        column("removed", "Retirés / Résolus", "measured"),
                        column("modified", "Modifiés", "measured"))));
        if (mermaid != null) {
            model.put("mermaid", mermaid);
            rootChildren.add("mermaid_diff");
            components.add(kex("mermaid_diff", "MermaidDiagram", "caption", "Diagramme diff d'architecture (Mermaid)",
                    "source", path("/mermaid"),
                    "note", "Vert : ajouté · Rouge : retiré · Orange : modifié."));
        }
        rootChildren.add("files");
        components.add(kex("files", "DataTable", "caption", "Livrables ARCH-DIFF", "rows", path("/files"),
                "note", path("/filesNote"), "columns", fileColumns()));
        components.add(0, basic("root", "Column", "children", rootChildren));
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> deltaRow(String surface, JsonNode added, JsonNode removed, JsonNode modified) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("surface", surface);
        row.put("added", counted(added));
        row.put("removed", counted(removed));
        row.put("modified", counted(modified));
        return row;
    }

    private static String comparedSources(JsonNode sources) {
        if (sources == null || !sources.isObject()) {
            return ".";
        }
        List<String> enabled = new ArrayList<>();
        sources.fields().forEachRemaining(entry -> {
            if (entry.getValue().asBoolean(false)) {
                enabled.add(entry.getKey());
            }
        });
        return enabled.isEmpty() ? "." : " · Sources comparées : " + String.join(", ", enabled) + ".";
    }

    private static String formatDeltaBadge(JsonNode delta) {
        if (delta == null || !delta.isNumber()) {
            return "delta non mesuré";
        }
        BigDecimal value = delta.decimalValue();
        String sign = value.signum() > 0 ? "+" : "";
        return sign + String.format(Locale.ROOT, "%.1f pts", value.doubleValue());
    }

    private static String deltaTone(JsonNode delta) {
        if (delta == null || !delta.isNumber()) {
            return "unknown";
        }
        int sign = delta.decimalValue().signum();
        return sign > 0 ? "ok" : sign < 0 ? "danger" : "info";
    }

    private static String deltaText(JsonNode added, JsonNode removed) {
        String a = added != null && added.isNumber() ? "+" + added.asLong() : "?";
        String r = removed != null && removed.isNumber() ? "-" + removed.asLong() : "?";
        return a + " / " + r;
    }
}
