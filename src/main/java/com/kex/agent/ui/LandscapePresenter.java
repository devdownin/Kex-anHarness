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
import static com.kex.agent.ui.AuditFields.counted;
import static com.kex.agent.ui.AuditFields.fileColumns;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Les vues transverses de MyArchitec sur plusieurs dépôts : {@code system_landscape} (applications,
 * appels, bases partagées) et {@code kafka_landscape} (topics, producteurs, consommateurs, groupes).
 *
 * <p>Ce que la vue s'interdit : lire « sans producteur » comme une absence prouvée quand un dépôt n'a
 * été lu qu'en partie. La couverture passe avant les constats, et nomme les dépôts concernés.
 */
@Component
public class LandscapePresenter implements SurfacePresenter {

    static final String SYSTEM = "system_landscape";
    static final String KAFKA = "kafka_landscape";

    private static final Map<String, String> TONES = Map.of("critique", "danger", "élevée", "danger",
            "moyenne", "warning", "faible", "info", "info", "info");
    private static final Map<String, String> KINDS = Map.of("kafka", "Kafka", "http", "HTTP",
            "shared_db", "base partagée", "backstage_depends_on", "déclaré (Backstage)");
    private static final Map<String, String> FORMATS = Map.of("html", "Page HTML", "docx", "Document Word",
            "md", "Texte Markdown", "json", "Données (JSON)", "mmd", "Diagramme (Mermaid)", "dot", "Diagramme (Graphviz)");

    private final AuditReportLinks links;

    public LandscapePresenter(AuditReportLinks links) {
        this.links = links;
    }

    @Override
    public String tool() {
        return SYSTEM;
    }

    @Override
    public Set<String> tools() {
        return Set.of(SYSTEM, KAFKA);
    }

    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return arguments == null ? List.of()
                : List.of(new SurfaceAction(SurfaceAction.REFRESH, "Rafraîchir", tool, arguments));
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        if (result == null || !result.path("summary").isObject() || !result.path("findings").isArray()) return Optional.empty();
        boolean kafka = result.path("topics").isArray() && result.path("consumer_groups").isArray();
        if (!kafka && !result.path("edges").isArray()) return Optional.empty();
        int max = limits.maxRows();
        JsonNode summary = result.get("summary");
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("title", kafka ? "Flux Kafka entre dépôts" : "Applications et dépendances");
        model.put("coverage", coverage(result, kafka));
        model.put("repositories", counted(summary.get(kafka ? "repositories" : "repositories_count")));
        model.put("applications", counted(summary.get(kafka ? "applications" : "applications_count")));
        model.put("links", counted(summary.get(kafka ? "topics" : "edges_count")));

        List<Map<String, Object>> findings = new ArrayList<>();
        result.get("findings").forEach(finding -> {
            if (!finding.isObject() || findings.size() >= max) return;
            Map<String, Object> row = new LinkedHashMap<>();
            String severity = textOr(finding, "severity", "UNKNOWN");
            row.put("severity", severity);
            row.put("tone", TONES.getOrDefault(severity, "unknown"));
            row.put("subject", textOr(finding, "subject", "—"));
            row.put("message", textOr(finding, "message", "—"));
            row.put("code", textOr(finding, "code", "—"));
            findings.add(row);
        });
        model.put("findings", findings);
        model.put("findingsNote", findings.isEmpty() ? "Aucun constat dans ce qui a été lu." : hidden(
                result.get("findings").size() - findings.size(), "constat", "constats", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> flows = kafka ? topics(result.get("topics"), max) : edges(result.get("edges"), max);
        int flowCount = result.get(kafka ? "topics" : "edges").size();
        model.put("flows", flows);
        model.put("flowsNote", flows.isEmpty() ? (kafka ? "Aucun topic nommé en clair dans le code lu."
                : "Aucun échange lu entre ces applications.")
                : hidden(flowCount - flows.size(), "ligne", "lignes", true, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> files = new ArrayList<>();
        JsonNode written = result.path(kafka ? "artifacts" : "written_files");
        for (String format : List.of("html", "docx", "md", "json", "mmd", "dot")) {
            if (text(written, format) != null) files.add(links.row(FORMATS.get(format), text(written, format)));
        }
        model.put("files", files);
        model.put("filesNote", files.isEmpty()
                ? "Aucun fichier écrit : l'outil n'a pas reçu de dossier de sortie." : links.access());

        List<String> rootChildren = new ArrayList<>(List.of("title", "coverage", "counts", "findings", "flows"));
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(kex("title", "Title", "text", path("/title")));
        components.add(basic("coverage", "Text", "text", path("/coverage")));
        components.add(basic("counts", "Row", "children", List.of("repositories", "applications", "links")));
        components.add(kex("repositories", "MeasuredValue", "label", "Dépôts lus", "value", path("/repositories")));
        components.add(kex("applications", "MeasuredValue", "label", "Applications", "value", path("/applications")));
        components.add(kex("links", "MeasuredValue", "label", kafka ? "Topics nommés" : "Échanges", "value", path("/links")));
        components.add(kex("findings", "DataTable", "caption", "Constats", "rows", path("/findings"),
                "note", path("/findingsNote"), "columns", List.of(
                        Map.of("key", "severity", "label", "Sévérité", "kind", "badge", "toneKey", "tone"),
                        column("subject", "Sujet", "text"), column("message", "Constat", "text"),
                        column("code", "Règle", "text"))));
        components.add(kex("flows", "DataTable", "caption", kafka ? "Topics" : "Échanges", "rows", path("/flows"),
                "note", path("/flowsNote"), "columns", kafka ? List.of(column("topic", "Topic", "text"),
                        column("producers", "Producteurs", "text"), column("consumers", "Consommateurs (groupe)", "text"),
                        column("status", "État", "text"))
                        : List.of(column("source", "De", "text"), column("target", "Vers", "text"),
                                column("kind", "Nature", "text"), column("detail", "Détail", "text"))));
        JsonNode ontology = result.path("domain_ontology");
        if (!kafka && ontology.isObject() && ontology.path("canonical_concepts").isArray()
                && !ontology.path("canonical_concepts").isEmpty()) {
            List<Map<String, Object>> concepts = new ArrayList<>();
            ontology.get("canonical_concepts").forEach(concept -> {
                if (!concept.isObject() || concepts.size() >= max) return;
                boolean cross = concept.path("cross_language").asBoolean(false);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("name", textOr(concept, "canonical_name", "—"));
                row.put("scope", cross ? "Polyglotte" : "Mono-langage");
                row.put("scopeTone", cross ? "ok" : "info");
                row.put("languages", String.join(", ", strings(concept.get("languages"))));
                row.put("applications", String.join(", ", strings(concept.get("applications"))));
                concepts.add(row);
            });
            model.put("ontology", concepts);
            int drifts = ontology.path("drift_findings").isArray() ? ontology.path("drift_findings").size() : 0;
            model.put("ontologyNote", drifts > 0
                    ? drifts + " dérive(s) SL-CONCEPT-DRIFT signalée(s) dans l'ontologie."
                    : "Concepts alignés entre dépôts (sans dérive SL-CONCEPT-DRIFT).");
            rootChildren.add("ontology");
            components.add(kex("ontology", "DataTable", "caption", "Ontologie polyglotte", "rows", path("/ontology"),
                    "note", path("/ontologyNote"), "columns", List.of(
                            column("name", "Concept", "text"),
                            Map.of("key", "scope", "label", "Portée", "kind", "badge", "toneKey", "scopeTone"),
                            column("languages", "Langages", "text"),
                            column("applications", "Applications", "text"))));
        }
        rootChildren.add("files");
        components.add(kex("files", "DataTable", "caption", "Fichiers", "rows", path("/files"),
                "note", path("/filesNote"), "columns", fileColumns()));
        components.add(0, basic("root", "Column", "children", rootChildren));
        return Optional.of(new Presentation(components, model));
    }

    private static String coverage(JsonNode result, boolean kafka) {
        String rule = "Lecture statique du code : un échange non lu n'est pas une absence d'échange.";
        if (!kafka) return rule;
        JsonNode coverage = result.path("coverage");
        if (coverage.path("complete").asBoolean(false)) return rule + " Chaque appel Kafka lu nomme son topic.";
        List<String> partial = strings(coverage.get("partial_repositories"));
        return rule + (partial.isEmpty() ? " Couverture non rendue par l'outil."
                : " Relevé partiel dans : " + String.join(", ", partial) + ".");
    }

    private static List<Map<String, Object>> edges(JsonNode edges, int max) {
        List<Map<String, Object>> rows = new ArrayList<>();
        edges.forEach(edge -> {
            if (!edge.isObject() || rows.size() >= max) return;
            String kind = textOr(edge, "kind", "—");
            rows.add(Map.of("source", textOr(edge, "source", "—"), "target", textOr(edge, "target", "—"),
                    "kind", KINDS.getOrDefault(kind, kind), "detail", textOr(edge, "detail", "—")));
        });
        return rows;
    }

    private static List<Map<String, Object>> topics(JsonNode topics, int max) {
        List<Map<String, Object>> rows = new ArrayList<>();
        topics.forEach(topic -> {
            if (!topic.isObject() || rows.size() >= max) return;
            rows.add(Map.of("topic", textOr(topic, "name", "—"), "producers", sides(topic.path("producers")),
                    "consumers", sides(topic.path("consumers")), "status", textOr(topic, "status", "—")));
        });
        return rows;
    }

    /** « billing (billing), shipping (billing) » : deux applications sous un même groupe se voient. */
    private static String sides(JsonNode sides) {
        List<String> names = new ArrayList<>();
        sides.forEach(side -> {
            List<String> groups = strings(side.get("groups"));
            names.add(textOr(side, "application", "—") + (groups.isEmpty() ? "" : " (" + String.join(", ", groups) + ")"));
        });
        return names.isEmpty() ? "—" : String.join(", ", names);
    }
}
