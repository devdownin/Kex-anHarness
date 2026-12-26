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
import static com.kex.agent.ui.AuditFields.column;
import static com.kex.agent.ui.AuditFields.fileColumns;
import static com.kex.agent.ui.AuditFields.reserves;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Les dossiers que MyArchitec écrit en plus du rapport d'audit : exploitation ({@code generate_dex}),
 * architecture applicative ({@code generate_daa}), architecture technique ({@code generate_dat}) et
 * dossier unifié ({@code build_project_dossier}). Une même vue : l'état du document, ce qui y manque,
 * et les fichiers à ouvrir.
 *
 * <p>Un document généré n'est pas un document terminé : son état passe avant ses liens, et les points
 * bloquants de l'outil sont listés, pas résumés en un compte.
 */
@Component
public class DossierPresenter implements SurfacePresenter {

    static final String DEX = "generate_dex";
    static final String DAA = "generate_daa";
    static final String DAT = "generate_dat";
    static final String UNIFIED = "build_project_dossier";

    private static final Map<String, String> FORMATS = linked("html", "Page HTML", "docx", "Document Word", "pdf", "Document PDF",
            "md", "Texte Markdown", "json", "Données (JSON)", "template", "Fichier à compléter (YAML)",
            "synthesis_docx", "Synthèse (Word)", "questions_docx", "Questions ouvertes (Word)",
            "answers", "Réponses à compléter (YAML)", "synthesis_md", "Synthèse (Markdown)",
            "questions_md", "Questions ouvertes (Markdown)");

    private static final Map<String, String> COMPLETENESS = Map.of("COMPLETE", "complet",
            "NEEDS_REVIEW", "à relire", "PARTIAL", "partiel");

    private final AuditReportLinks links;

    public DossierPresenter(AuditReportLinks links) {
        this.links = links;
    }

    @Override
    public String tool() {
        return DEX;
    }

    @Override
    public Set<String> tools() {
        return Set.of(DEX, DAA, DAT, UNIFIED);
    }

    /** Ce que la forme du résultat dit du document : l'outil n'est pas nommé dans son résultat. */
    private record State(String title, String status, String tone, String facts, String todoCaption, List<String> todo) { }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        State state = result == null || result.has("error") ? null : state(result);
        if (state == null) return Optional.empty();
        int max = limits.maxRows();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("title", state.title());
        model.put("status", state.status());
        model.put("statusTone", state.tone());
        model.put("facts", state.facts());
        model.put("reserves", reserves("Réserves de l'outil", strings(result.get("warnings"))));
        List<Map<String, Object>> todo = new ArrayList<>();
        state.todo().stream().limit(max).forEach(item -> todo.add(Map.of("item", item)));
        model.put("todo", todo);
        model.put("todoNote", todo.isEmpty() ? "L'outil n'en signale aucun."
                : hidden(state.todo().size() - todo.size(), "point", "points", false, "kex.ui.a2ui.max-rows"));
        List<Map<String, Object>> files = files(result, max);
        model.put("files", files);
        model.put("filesNote", files.isEmpty() ? "Aucun fichier rendu par l'outil." : "");
        model.put("access", links.access());

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "facts", "reserves", "files", "access", "todo")));
        components.add(basic("header", "Row", "children", List.of("title", "status"), "align", "center"));
        components.add(kex("title", "Title", "text", path("/title")));
        components.add(kex("status", "StatusBadge", "text", path("/status"), "tone", path("/statusTone")));
        components.add(basic("facts", "Text", "text", path("/facts")));
        components.add(basic("reserves", "Text", "text", path("/reserves")));
        components.add(kex("files", "DataTable", "caption", "Fichiers", "rows", path("/files"),
                "note", path("/filesNote"), "columns", fileColumns()));
        components.add(basic("access", "Text", "text", path("/access"), "variant", "caption"));
        components.add(kex("todo", "DataTable", "caption", state.todoCaption(), "rows", path("/todo"),
                "note", path("/todoNote"), "columns", List.of(column("item", "Point", "text"))));
        return Optional.of(new Presentation(components, model));
    }

    private static State state(JsonNode result) {
        JsonNode summary = result.path("summary");
        if (text(result, "index_path") != null) return unified(result);
        if (!result.path("generated_files").isObject()) return null;
        if (result.path("completeness").isObject()) return technical(result);
        if (summary.path("blocking").isArray()) return operations(summary);
        return summary.path("domains").isNumber() ? application(summary) : null;
    }

    private static State operations(JsonNode summary) {
        boolean ready = summary.path("ready").asBoolean(false);
        return new State("Dossier d'exploitation", textOr(summary, "verdict", "verdict non rendu"),
                ready ? "ok" : "warning", "Complétude : " + number(summary, "score") + " sur 100 ("
                + textOr(summary, "level", "niveau non rendu") + ") · " + number(summary, "missing_fields")
                + " champ(s) à renseigner · " + number(summary, "reserves") + " réserve(s).",
                "À traiter avant la production", strings(summary.get("blocking")));
    }

    private static State application(JsonNode summary) {
        JsonNode questions = summary.path("questions");
        boolean open = !questions.isNumber() || questions.asInt() > 0;
        return new State("Dossier d'architecture applicative", !questions.isNumber() ? "questions non comptées"
                : open ? questions.asInt() + " question(s) ouverte(s)" : "sans question ouverte", open ? "warning" : "ok",
                number(summary, "components") + " composant(s) · " + number(summary, "endpoints") + " point(s) d'entrée · "
                        + number(summary, "flows") + " flux · " + number(summary, "rules") + " règle(s) · "
                        + number(summary, "entities") + " entité(s).",
                "Limites de la lecture", summary.path("limits").asInt(0) == 0 ? List.of()
                        : List.of(summary.path("limits").asInt() + " limite(s) de lecture, détaillées dans le document."));
    }

    private static State technical(JsonNode result) {
        JsonNode completeness = result.get("completeness");
        String status = textOr(completeness, "status", "UNKNOWN");
        List<String> todo = new ArrayList<>(strings(completeness.get("human_validations_required")));
        todo.addAll(strings(completeness.get("missing_items")));
        return new State("Dossier d'architecture technique", COMPLETENESS.getOrDefault(status, status),
                "COMPLETE".equals(status) ? "ok" : COMPLETENESS.containsKey(status) ? "warning" : "unknown",
                number(completeness, "covered_sections") + " section(s) couverte(s) sur "
                        + number(completeness, "total_sections") + " · " + number(result, "divergences_count")
                        + " divergence(s) entre le code et le déclaré.",
                "À valider ou à renseigner", todo);
    }

    private static State unified(JsonNode result) {
        JsonNode check = result.path("cross_validation");
        boolean known = check.path("valid").isBoolean();
        boolean valid = check.path("valid").asBoolean(false);
        JsonNode summary = check.path("summary");
        List<String> todo = new ArrayList<>(strings(check.get("errors")));
        todo.addAll(strings(check.get("warnings")));
        todo.addAll(strings(result.path("coherence").get("warnings")));
        return new State("Dossier unifié du projet", !known ? "cohérence non contrôlée"
                : valid ? "sans contradiction relevée" : "documents contradictoires", !known ? "unknown" : valid ? "ok" : "danger",
                "Contrôles entre documents : " + number(summary, "passed") + " réussi(s), " + number(summary, "failed")
                        + " en échec, " + number(summary, "skipped") + " non faits faute de matière.",
                "Contradictions et réserves", todo);
    }

    private List<Map<String, Object>> files(JsonNode result, int max) {
        Map<String, String> found = new LinkedHashMap<>();
        if (text(result, "index_path") != null) found.put("Sommaire du dossier", text(result, "index_path"));
        JsonNode audit = result.path("audit").path("generated_files");
        add(found, "Audit — ", audit);
        add(found, "Spécifications — ", result.path("specs").path("generated_files"));
        add(found, "", result.path("front"));
        add(found, "", result.path("generated_files"));
        List<Map<String, Object>> rows = new ArrayList<>();
        found.forEach((label, file) -> { if (rows.size() < max) rows.add(links.row(label, file)); });
        return rows;
    }

    /** Les formats connus dans leur ordre de lecture, puis les autres sous leur clé. */
    private static void add(Map<String, String> found, String prefix, JsonNode files) {
        FORMATS.forEach((key, label) -> { if (text(files, key) != null) found.put(prefix + label, text(files, key)); });
        files.properties().forEach(entry -> {
            if (!FORMATS.containsKey(entry.getKey()) && entry.getValue().isTextual()) {
                found.put(prefix + entry.getKey(), entry.getValue().textValue());
            }
        });
    }

    /** Un nombre absent se dit : « — », jamais zéro. */
    private static String number(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asText() : "—";
    }

    private static Map<String, String> linked(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
        return map;
    }
}
