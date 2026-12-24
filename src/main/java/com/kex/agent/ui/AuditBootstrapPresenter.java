// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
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
import static com.kex.agent.ui.AuditFields.abbreviated;
import static com.kex.agent.ui.AuditFields.column;
import static com.kex.agent.ui.AuditFields.counted;
import static com.kex.agent.ui.AuditFields.fileColumns;
import static com.kex.agent.ui.AuditFields.hotspot;
import static com.kex.agent.ui.AuditFields.hotspotColumns;
import static com.kex.agent.ui.AuditFields.reserves;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Le pré-audit de MyArchitec ({@code bootstrap_audit}) : ce que la collecte déterministe a trouvé
 * avant qu'un humain ou le modèle n'évalue quoi que ce soit.
 *
 * <p>La vue sépare ce qui est relevé (langages, cycles, alertes d'analyse) de ce qui reste à faire :
 * les constats sont dits « candidats », les exigences « pré-évaluées », et les limites de la collecte
 * (contrôles non exécutés, historique superficiel) passent avant les tableaux.
 */
@Component
public class AuditBootstrapPresenter implements SurfacePresenter {

    static final String TOOL = "bootstrap_audit";
    /** La même collecte, livrables compris : même vue, plus les documents écrits. */
    static final String COMPLETE = "run_pre_audit";

    private static final List<String[]> DELIVERABLES = List.of(
            new String[] {"html", "Portail de l'audit (HTML)"}, new String[] {"docx", "Rapport Word"},
            new String[] {"pdf", "Rapport PDF"},
            new String[] {"md", "Synthèse Markdown"}, new String[] {"review_sheet", "Fiche de revue (YAML)"},
            new String[] {"dat_html", "Architecture technique (HTML)"},
            new String[] {"dat_docx", "Architecture technique (Word)"});

    private final AuditReportLinks links;

    public AuditBootstrapPresenter(AuditReportLinks links) {
        this.links = links;
    }

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Set<String> tools() {
        return Set.of(TOOL, COMPLETE);
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode overview = result == null ? null : result.get("overview");
        if (overview == null || !overview.isObject()) return Optional.empty();
        int max = limits.maxRows();

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("audit", textOr(result, "audit_id", "audit sans identifiant"));
        model.put("version", version(overview));
        model.put("reserves", reserves("Limites de la collecte", strings(overview.get("limitations"))));
        model.put("requirements", counted(overview.get("requirements_count")));
        model.put("preEvaluated", counted(overview.get("pre_evaluated_requirements")));
        model.put("candidates", counted(overview.get("candidate_findings")));
        model.put("blocking", counted(overview.get("cat_blocking_count")));
        List<String> packs = strings(overview.get("active_packs"));
        List<String> frameworks = strings(overview.get("frameworks"));
        List<String> tools = strings(overview.get("available_tools"));
        model.put("context", "Référentiel : " + (packs.isEmpty() ? "packs non précisés" : String.join(", ", packs))
                + ". Frameworks : " + (frameworks.isEmpty() ? "aucun reconnu" : String.join(", ", frameworks))
                + ". Outils disponibles : " + (tools.isEmpty() ? "aucun" : String.join(", ", tools)) + ".");

        List<Map<String, Object>> languages = new ArrayList<>();
        overview.path("languages").forEach(language -> {
            if (!language.isObject() || languages.size() >= max) return;
            languages.add(Map.of("name", textOr(language, "name", "—"),
                    "files", number(language.get("files")) == null ? "—" : language.get("files").numberValue(),
                    "lines", number(language.get("lines")) == null ? "—" : language.get("lines").numberValue()));
        });
        model.put("languages", languages);
        model.put("languagesNote", languages.isEmpty() ? "Aucun langage reconnu." : hidden(
                overview.path("languages").size() - languages.size(), "langage", "langages", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> cycles = new ArrayList<>();
        overview.path("module_cycles").forEach(cycle -> { if (cycles.size() < max) cycles.add(DependencyGraphPresenter.cycle("Modules", strings(cycle))); });
        overview.path("package_cycles").forEach(cycle -> { if (cycles.size() < max) cycles.add(DependencyGraphPresenter.cycle("Paquets", strings(cycle))); });
        int cycleCount = overview.path("module_cycles").size() + overview.path("package_cycles").size();
        model.put("cycles", cycles);
        model.put("cyclesNote", !overview.path("module_cycles").isArray() && !overview.path("package_cycles").isArray()
                ? "Cycles non rendus par l'outil."
                : cycleCount == 0 ? "Aucun cycle entre modules ni entre paquets."
                : hidden(cycleCount - cycles.size(), "cycle", "cycles", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> rules = new ArrayList<>();
        overview.path("ast_issues_by_rule").properties().forEach(entry -> {
            if (rules.size() < max) rules.add(Map.of("rule", entry.getKey(),
                    "count", entry.getValue().isNumber() ? entry.getValue().numberValue() : "—"));
        });
        model.put("rules", rules);
        model.put("rulesNote", rules.isEmpty() ? "Aucune alerte d'analyse syntaxique." : "");

        List<Map<String, Object>> hotspots = new ArrayList<>();
        overview.path("top_debt_hotspots").forEach(item -> { if (item.isObject() && hotspots.size() < max) hotspots.add(hotspot(item)); });
        model.put("hotspots", hotspots);
        model.put("hotspotsNote", hotspots.isEmpty() ? "Aucun point chaud rendu par l'outil." : "");

        List<Map<String, Object>> files = new ArrayList<>();
        JsonNode written = result.path("files");
        for (String[] deliverable : DELIVERABLES) {
            if (text(written, deliverable[0]) != null) files.add(links.row(deliverable[1], text(written, deliverable[0])));
        }
        boolean delivered = !files.isEmpty();
        if (text(written, "audit_results") != null) files.add(links.row("Résultats de l'audit (JSON)", text(written, "audit_results")));
        if (text(written, "manifest") != null) files.add(links.row("Manifeste de l'audit", text(written, "manifest")));
        strings(written.get("diagrams_mmd")).forEach(diagram -> {
            if (files.size() < max) files.add(links.row("Diagramme " + AuditReportLinks.name(diagram), diagram));
        });
        model.put("files", files);
        model.put("filesNote", files.isEmpty() ? "Aucun fichier écrit par l'outil." : "");
        model.put("next", delivered
                ? "Documents écrits avant toute évaluation : les constats y sont des candidats. "
                        + "get_review_queue dit ce qu'un humain doit trancher d'abord."
                : "Ces constats sont des candidats : ils attendent l'évaluation, puis validate_audit_results "
                        + "et generate_audit_report pour la synthèse et les livrables.");

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "version", "reserves", "measures",
                "context", "languages", "cycles", "rules", "hotspots", "files", "next")));
        components.add(basic("header", "Row", "children", List.of("title", "audit"), "align", "center"));
        components.add(kex("title", "Title", "text", "Pré-audit d'architecture"));
        components.add(basic("audit", "Text", "text", path("/audit"), "variant", "caption"));
        components.add(basic("version", "Text", "text", path("/version"), "variant", "caption"));
        components.add(basic("reserves", "Text", "text", path("/reserves")));
        components.add(basic("measures", "Row", "children", List.of("requirements", "pre_evaluated", "candidates", "blocking")));
        components.add(kex("requirements", "MeasuredValue", "label", "Exigences du référentiel", "value", path("/requirements")));
        components.add(kex("pre_evaluated", "MeasuredValue", "label", "Pré-évaluées sans modèle", "value", path("/preEvaluated")));
        components.add(kex("candidates", "MeasuredValue", "label", "Constats candidats", "value", path("/candidates")));
        components.add(kex("blocking", "MeasuredValue", "label", "Exigences bloquantes (Go/No-Go)", "value", path("/blocking")));
        components.add(basic("context", "Text", "text", path("/context"), "variant", "caption"));
        components.add(kex("languages", "DataTable", "caption", "Langages", "rows", path("/languages"),
                "note", path("/languagesNote"), "columns", List.of(column("name", "Langage", "text"),
                        column("files", "Fichiers", "number"), column("lines", "Lignes", "number"))));
        components.add(kex("cycles", "DataTable", "caption", "Cycles de dépendances", "rows", path("/cycles"),
                "note", path("/cyclesNote"), "columns", List.of(column("graph", "Graphe", "text"),
                        column("size", "Membres", "number"), column("root", "Préfixe commun", "text"),
                        column("members", "Composants du cycle", "text"))));
        components.add(kex("rules", "DataTable", "caption", "Alertes de l'analyse syntaxique", "rows", path("/rules"),
                "note", path("/rulesNote"), "columns", List.of(column("rule", "Règle", "text"),
                        column("count", "Occurrences", "number"))));
        components.add(kex("hotspots", "DataTable", "caption", "Points chauds de dette", "rows", path("/hotspots"),
                "note", path("/hotspotsNote"), "columns", hotspotColumns()));
        components.add(kex("files", "DataTable", "caption", "Fichiers écrits", "rows", path("/files"),
                "note", path("/filesNote"), "columns", fileColumns()));
        components.add(basic("next", "Text", "text", path("/next"), "variant", "caption"));
        return Optional.of(new Presentation(components, model));
    }

    private static String version(JsonNode overview) {
        String commit = text(overview, "commit");
        String digest = text(overview, "directory_sha256");
        String kind = textOr(overview, "source_kind", "source non précisée");
        return "Source : " + kind + " · " + (commit != null ? "commit " + abbreviated(commit)
                : digest != null ? "empreinte " + abbreviated(digest) : "version non identifiée") + ".";
    }
}
