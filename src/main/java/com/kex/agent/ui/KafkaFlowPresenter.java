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
import static com.kex.agent.ui.AuditFields.fileColumns;
import static com.kex.agent.ui.AuditFields.source;
import static com.kex.agent.ui.AuditFields.strings;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * Le graphe des flux Kafka de MyArchitec ({@code kafka_flow_graph}) : qui produit et qui consomme
 * chaque topic, par service, et si ce service accède à une base de données.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>dire qu'un service est « sans base » — l'outil n'a rien lu, la colonne dit « aucun accès lu » ;</li>
 *   <li>taire les appels sans nom de topic — ils sont listés avec leur fichier, et le badge dit « relevé
 *       partiel » ;</li>
 *   <li>compter un compte absent comme zéro — un service sans le champ {@code unresolved} est non mesuré.</li>
 * </ul>
 */
@Component
public class KafkaFlowPresenter implements SurfacePresenter {

    static final String TOOL = "kafka_flow_graph";

    private final AuditReportLinks links;

    public KafkaFlowPresenter(AuditReportLinks links) {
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
        if (result == null || result.has("error") || !result.path("services").isArray() || !result.path("topics").isArray()) {
            return Optional.empty();
        }
        int max = limits.maxRows();
        boolean complete = result.path("coverage").path("complete").asBoolean(false);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("source", source(result.get("source")));
        model.put("verdict", complete ? "relevé complet" : "relevé partiel");
        model.put("verdictTone", complete ? "ok" : "warning");
        model.put("coverage", coverage(result));
        model.put("serviceCount", Map.of("measured", true, "value", result.get("services").size()));
        model.put("topicCount", Map.of("measured", true, "value", result.get("topics").size()));
        model.put("unresolvedCount", result.path("unresolved").isArray()
                ? Map.of("measured", true, "value", result.get("unresolved").size())
                : Map.of("measured", false, "reason", "absent du résultat de l'outil"));

        List<Map<String, Object>> services = services(result, max);
        model.put("services", services);
        model.put("servicesNote", note(result.get("services").size(), services.size(), "service", "services",
                "Aucun service n'échange par Kafka dans le code lu."));

        List<Map<String, Object>> topics = new ArrayList<>();
        result.get("topics").forEach(topic -> {
            if (!topic.isObject() || topics.size() >= max) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("topic", textOr(topic, "name", "—"));
            row.put("producers", joined(topic.get("producers")));
            row.put("consumers", joined(topic.get("consumers")));
            row.put("note", textOr(topic, "note", ""));
            topics.add(row);
        });
        model.put("topics", topics);
        model.put("topicsNote", note(result.get("topics").size(), topics.size(), "topic", "topics",
                "Aucun topic nommé en clair dans le code lu."));

        List<Map<String, Object>> unresolved = new ArrayList<>();
        result.path("unresolved").forEach(item -> {
            if (!item.isObject() || unresolved.size() >= max) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("site", textOr(item, "path", "—") + ":" + item.path("line").asInt(0));
            row.put("service", textOr(item, "service", "—"));
            row.put("role", "produces".equals(text(item, "role")) ? "envoi" : "lecture");
            row.put("reason", textOr(item, "reason", "—"));
            unresolved.add(row);
        });
        model.put("unresolved", unresolved);
        model.put("unresolvedNote", note(result.path("unresolved").size(), unresolved.size(), "appel", "appels",
                "Chaque appel Kafka lu nomme son topic."));

        List<String> files = new ArrayList<>(strings(result.path("artifacts").get("png_files")));
        files.addAll(strings(result.path("artifacts").get("mmd_files")));
        List<Map<String, Object>> diagrams = links.rows(files.subList(0, Math.min(max, files.size())));
        model.put("diagrams", diagrams);
        model.put("diagramsNote", diagrams.isEmpty()
                ? "Aucun diagramme écrit : l'outil n'a pas reçu de dossier de sortie." : links.access());

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "source", "coverage", "counts", "services", "topics", "unresolved", "diagrams")));
        components.add(basic("header", "Row", "children", List.of("title", "verdict"), "align", "center"));
        components.add(kex("title", "Title", "text", "Flux Kafka par service"));
        components.add(kex("verdict", "StatusBadge", "text", path("/verdict"), "tone", path("/verdictTone")));
        components.add(basic("source", "Text", "text", path("/source"), "variant", "caption"));
        components.add(basic("coverage", "Text", "text", path("/coverage")));
        components.add(basic("counts", "Row", "children", List.of("service_count", "topic_count", "unresolved_count")));
        components.add(kex("service_count", "MeasuredValue", "label", "Services", "value", path("/serviceCount")));
        components.add(kex("topic_count", "MeasuredValue", "label", "Topics nommés", "value", path("/topicCount")));
        components.add(kex("unresolved_count", "MeasuredValue", "label", "Appels sans nom de topic",
                "value", path("/unresolvedCount")));
        components.add(kex("services", "DataTable", "caption", "Services, topics et bases de données",
                "rows", path("/services"), "note", path("/servicesNote"), "columns", serviceColumns()));
        components.add(kex("topics", "DataTable", "caption", "Topics", "rows", path("/topics"),
                "note", path("/topicsNote"), "columns", List.of(column("topic", "Topic", "text"),
                        column("producers", "Producteurs", "text"), column("consumers", "Consommateurs", "text"),
                        column("note", "Remarque", "text"))));
        components.add(kex("unresolved", "DataTable", "caption", "Appels dont le topic n'a pas pu être lu",
                "rows", path("/unresolved"), "note", path("/unresolvedNote"), "columns", List.of(
                        column("site", "Fichier", "text"), column("service", "Service", "text"),
                        column("role", "Nature", "text"), column("reason", "Pourquoi", "text"))));
        components.add(kex("diagrams", "DataTable", "caption", "Diagrammes", "rows", path("/diagrams"),
                "note", path("/diagramsNote"), "columns", fileColumns()));
        return Optional.of(new Presentation(components, model));
    }

    /** Une ligne par service : ce qu'il produit, consomme, et sa base — partagé avec la cartographie. */
    static List<Map<String, Object>> services(JsonNode graph, int max) {
        List<Map<String, Object>> rows = new ArrayList<>();
        graph.path("services").forEach(service -> {
            if (!service.isObject() || rows.size() >= max) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("service", textOr(service, "name", "—"));
            row.put("produces", joined(service.get("produces")));
            row.put("consumes", joined(service.get("consumes")));
            row.put("groups", groups(service));
            row.put("database", database(service.path("database")));
            row.put("unresolved", service.path("unresolved").isNumber()
                    ? Map.of("measured", true, "value", service.get("unresolved").intValue())
                    : Map.of("measured", false, "reason", "absent du résultat de l'outil"));
            rows.add(row);
        });
        return rows;
    }

    static List<Map<String, Object>> serviceColumns() {
        return List.of(column("service", "Service", "text"), column("produces", "Produit", "text"),
                column("consumes", "Consomme", "text"), column("groups", "Groupes", "text"),
                column("database", "Base de données", "text"),
                Map.of("key", "unresolved", "label", "Appels sans nom", "kind", "measured"));
    }

    /** Les groupes de consommateurs lus ; un consommateur sans groupe lu est « non lu », pas « sans groupe ». */
    static String groups(JsonNode service) {
        JsonNode groups = service.get("consumer_groups");
        if (groups == null || !groups.isArray()) return "non rendu par l'outil";
        List<String> names = new ArrayList<>();
        groups.forEach(group -> names.add(group.path("group").asText()));
        if (!names.isEmpty()) return String.join(", ", names);
        return service.path("consumes").isEmpty() ? "—" : "non lu";
    }

    /** « PostgreSQL / JPA », « JDBC (pilote PostgreSQL) », ou « aucun accès lu » — jamais « aucune base ». */
    static String database(JsonNode database) {
        if (!database.isObject()) return "non rendu par l'outil";
        if (!database.path("detected").asBoolean(false)) return "aucun accès lu";
        List<String> technologies = strings(database.get("technologies"));
        String label = String.join(" / ", technologies.subList(0, Math.min(3, technologies.size())));
        List<String> drivers = new ArrayList<>(strings(database.get("declared_drivers")));
        drivers.removeAll(technologies);
        return drivers.isEmpty() ? label : label + " (pilote " + String.join(", ", drivers.subList(0, Math.min(2, drivers.size()))) + ")";
    }

    static String coverage(JsonNode graph) {
        JsonNode coverage = graph.path("coverage");
        List<String> reasons = strings(coverage.get("reasons"));
        String rule = textOr(coverage, "note", "Un graphe statique partiel ne prouve ni l'absence d'un flux ni celle d'une base.");
        return reasons.isEmpty() ? rule + " Ici, chaque appel lu nomme son topic."
                : rule + " Ici : " + String.join(" ; ", reasons) + ".";
    }

    private static String joined(JsonNode names) {
        List<String> list = strings(names);
        return list.isEmpty() ? "—" : String.join(", ", list);
    }

    private static String note(int total, int shown, String one, String many, String empty) {
        return total == 0 ? empty : hidden(total - shown, one, many, false, "kex.ui.a2ui.max-rows");
    }
}
