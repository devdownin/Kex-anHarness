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
import static com.kex.agent.ui.AuditFields.fileColumns;
import static com.kex.agent.ui.AuditFields.reserves;
import static com.kex.agent.ui.AuditFields.strings;

/**
 * Les livrables d'un audit MyArchitec ({@code generate_audit_report}) : le portail HTML, le rapport
 * Word, la synthèse Markdown et les graphiques, chacun ouvrable d'un clic quand la route
 * {@code /reports/} est configurée.
 *
 * <p>Le lien est construit par {@link AuditReportLinks} depuis la configuration et le chemin rendu
 * par l'outil ; un fichier hors du dossier publié est nommé sans lien, avec la raison.
 */
@Component
public class AuditReportPresenter implements SurfacePresenter {

    static final String TOOL = "generate_audit_report";

    /** Le portail d'abord : c'est lui qu'on partage. */
    private static final Map<String, String> FORMATS = linked(
            "html", "Portail de l'audit (HTML)", "docx", "Rapport Word", "md", "Synthèse Markdown", "pdf", "Rapport PDF");

    private static final Map<String, String> CHARTS = linked(
            "maturity_gauge", "Jauge de maturité", "findings_severity", "Constats par sévérité",
            "domain_radar", "Maturité par domaine", "compliance_by_domain", "Conformité par domaine",
            "debt_hotspots", "Points chauds de dette");

    private final AuditReportLinks links;

    public AuditReportPresenter(AuditReportLinks links) {
        this.links = links;
    }

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        if (result == null || !result.path("generated_files").isObject()) return Optional.empty();
        boolean qa = result.path("qa_valid").asBoolean(false);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("qa", result.path("qa_valid").isBoolean() ? (qa ? "QA conforme" : "QA non conforme") : "QA non rendue");
        model.put("qaTone", result.path("qa_valid").isBoolean() ? (qa ? "ok" : "danger") : "unknown");
        List<Map<String, Object>> files = rows(result.get("generated_files"), FORMATS, limits.maxRows());
        List<Map<String, Object>> charts = rows(result.path("charts"), CHARTS, limits.maxRows());
        model.put("files", files);
        model.put("filesNote", files.isEmpty() ? "Aucun livrable rendu par l'outil." : "");
        model.put("charts", charts);
        model.put("chartsNote", charts.isEmpty() ? "Aucun graphique rendu par l'outil." : "");
        model.put("access", links.configured()
                ? "Les liens ouvrent la route /reports/ du serveur MyArchitec, dans un nouvel onglet."
                : "Les fichiers sont nommés sans lien : kex.ui.a2ui.audit-reports.base-url n'est pas configurée.");
        model.put("reserves", reserves("Limites de la génération", strings(result.get("limitations"))));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "access", "files", "charts", "reserves")));
        components.add(basic("header", "Row", "children", List.of("title", "qa"), "align", "center"));
        components.add(kex("title", "Title", "text", "Livrables de l'audit"));
        components.add(kex("qa", "StatusBadge", "text", path("/qa"), "tone", path("/qaTone")));
        components.add(basic("access", "Text", "text", path("/access"), "variant", "caption"));
        components.add(kex("files", "DataTable", "caption", "Documents", "rows", path("/files"),
                "note", path("/filesNote"), "columns", fileColumns()));
        components.add(kex("charts", "DataTable", "caption", "Graphiques", "rows", path("/charts"),
                "note", path("/chartsNote"), "columns", fileColumns()));
        components.add(basic("reserves", "Text", "text", path("/reserves"), "variant", "caption"));
        return Optional.of(new Presentation(components, model));
    }

    /** Les formats connus d'abord, dans leur ordre ; un format inconnu garde sa clé pour libellé. */
    private List<Map<String, Object>> rows(JsonNode files, Map<String, String> known, int max) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (files == null || !files.isObject()) return rows;
        List<String> keys = new ArrayList<>(known.keySet());
        files.fieldNames().forEachRemaining(key -> { if (!keys.contains(key)) keys.add(key); });
        for (String key : keys) {
            JsonNode file = files.get(key);
            if (file == null || !file.isTextual() || rows.size() >= max) continue;
            rows.add(links.row(known.getOrDefault(key, key), file.textValue()));
        }
        return rows;
    }

    private static Map<String, String> linked(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }
}
