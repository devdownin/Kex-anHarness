// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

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
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * La cartographie de MyArchitec ({@code architecture_map}) : le style observé, les couches, ce que
 * l'application expose et appelle, ses bases et ses brokers, ses flux critiques et ses diagrammes.
 *
 * <p>Tout est « détecté dans le code », et la vue le dit : un broker cité par un fichier de
 * configuration n'est pas un broker joint. Les diagrammes Mermaid ne sont pas dessinés ici — la console
 * n'embarque pas de moteur de rendu — mais ouverts depuis la route {@code /reports/} de MyArchitec.
 */
@Component
public class ArchitectureMapPresenter implements SurfacePresenter {

    static final String TOOL = "architecture_map";

    /** Le nom lisible d'une sorte d'interface ; une sorte inconnue garde le mot de l'outil. */
    private static final Map<String, String> KINDS = Map.of(
            "http_endpoint", "Point d'entrée HTTP", "rest_controller", "Contrôleur REST",
            "scheduled_job", "Tâche planifiée", "message_listener", "Consommateur de messages",
            "kafka_consumer", "Consommateur Kafka", "kafka_producer", "Producteur Kafka",
            "http_client", "Client HTTP", "grpc_client", "Client gRPC");

    private final AuditReportLinks links;

    public ArchitectureMapPresenter(AuditReportLinks links) {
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
        if (result == null || !result.path("layers_distribution").isObject() && !result.path("entry_points").isArray()) {
            return Optional.empty();
        }
        int max = limits.maxRows();
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("source", source(result.get("source")));
        model.put("style", "Style observé : " + textOr(result, "architectural_style_observation", "non qualifié par l'outil") + ".");

        List<Map<String, Object>> layers = new ArrayList<>();
        result.path("layers_distribution").properties().forEach(entry -> {
            if (layers.size() < max) layers.add(Map.of("layer", entry.getKey(), "files", number(entry.getValue()) == null
                    ? "—" : entry.getValue().numberValue()));
        });
        model.put("layers", layers);
        model.put("layersNote", layers.isEmpty() ? "Aucune couche reconnue par l'outil." : "");

        List<Map<String, Object>> leaks = new ArrayList<>();
        result.path("layer_leak_signals").forEach(item -> { if (leaks.size() < max) leaks.add(Map.of("signal", signal(item))); });
        model.put("leaks", leaks);
        int leakCount = result.path("layer_leak_signals").size();
        model.put("leaksNote", leakCount == 0 ? "Aucune fuite entre couches relevée par l'heuristique."
                : hidden(leakCount - leaks.size(), "signal", "signaux", false, "kex.ui.a2ui.max-rows"));

        List<Map<String, Object>> interfaces = new ArrayList<>();
        interfaces.addAll(kinds(result.path("entry_points"), "Exposé"));
        interfaces.addAll(kinds(result.path("outbound_integrations"), "Appelé"));
        model.put("interfaces", interfaces);
        model.put("interfacesNote", interfaces.isEmpty() ? "Aucun point d'entrée ni appel sortant détecté." : "");

        List<Map<String, Object>> infrastructure = new ArrayList<>();
        infrastructure.addAll(infrastructure(result.path("brokers"), "Broker", max));
        infrastructure.addAll(infrastructure(result.path("datastores"), "Base de données", max - infrastructure.size()));
        model.put("infrastructure", infrastructure);
        model.put("infrastructureNote", infrastructure.isEmpty() ? "Aucun broker ni base de données détecté dans le code." : "");

        // Le graphe des flux Kafka n'existe que si le code échange par Kafka : absent, la table l'est aussi.
        JsonNode kafkaFlow = result.path("kafka_flow");
        boolean hasKafka = kafkaFlow.isObject() && kafkaFlow.path("services").isArray();
        if (hasKafka) {
            List<Map<String, Object>> kafka = KafkaFlowPresenter.services(kafkaFlow, max);
            model.put("kafka", kafka);
            model.put("kafkaNote", (KafkaFlowPresenter.coverage(kafkaFlow) + " " + hidden(kafkaFlow.get("services").size()
                    - kafka.size(), "service", "services", false, "kex.ui.a2ui.max-rows")).strip());
        }

        List<Map<String, Object>> flows = new ArrayList<>();
        result.path("critical_flows").forEach(flow -> {
            if (!flow.isObject() || flows.size() >= max) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entry", textOr(flow, "entry_symbol", "—"));
            String at = text(flow, "entry_path");
            row.put("where", at == null ? "—" : at + (flow.path("entry_line").isNumber() ? ":" + flow.get("entry_line").intValue() : ""));
            row.put("participants", String.join(" → ", strings(flow.get("participants"))));
            flows.add(row);
        });
        model.put("flows", flows);
        int flowCount = result.path("critical_flows").size();
        model.put("flowsNote", flowCount == 0 ? "Aucun flux critique reconstitué."
                : hidden(flowCount - flows.size(), "flux", "flux", false, "kex.ui.a2ui.max-rows"));

        List<String> diagramFiles = new ArrayList<>(strings(result.path("artifacts").get("png_files")));
        diagramFiles.addAll(strings(result.path("artifacts").get("mmd_files")));
        List<Map<String, Object>> diagrams = links.rows(diagramFiles.subList(0, Math.min(max, diagramFiles.size())));
        model.put("diagrams", diagrams);
        model.put("diagramsNote", diagrams.isEmpty() ? "Aucun diagramme écrit par l'outil."
                : hidden(diagramFiles.size() - diagrams.size(), "diagramme", "diagrammes", false, "kex.ui.a2ui.max-rows"));
        model.put("detected", "Tout ce qui suit est détecté dans le code et la configuration : une dépendance citée "
                + "n'est pas une connexion vérifiée.");

        List<Map<String, Object>> components = new ArrayList<>();
        List<String> children = new ArrayList<>(List.of("title", "source", "style", "detected", "layers",
                "leaks", "interfaces", "infrastructure", "flows", "diagrams"));
        if (hasKafka) children.add(children.indexOf("flows"), "kafka");
        components.add(basic("root", "Column", "children", children));
        components.add(kex("title", "Title", "text", "Cartographie de l'application"));
        components.add(basic("source", "Text", "text", path("/source"), "variant", "caption"));
        components.add(basic("style", "Text", "text", path("/style")));
        components.add(basic("detected", "Text", "text", path("/detected"), "variant", "caption"));
        components.add(kex("layers", "DataTable", "caption", "Couches", "rows", path("/layers"), "note", path("/layersNote"),
                "columns", List.of(column("layer", "Couche", "text"), column("files", "Fichiers", "number"))));
        components.add(kex("leaks", "DataTable", "caption", "Fuites entre couches", "rows", path("/leaks"),
                "note", path("/leaksNote"), "columns", List.of(column("signal", "Signal", "text"))));
        components.add(kex("interfaces", "DataTable", "caption", "Ce que l'application expose et appelle",
                "rows", path("/interfaces"), "note", path("/interfacesNote"), "columns", List.of(
                        column("direction", "Sens", "text"), column("kind", "Nature", "text"),
                        column("count", "Occurrences", "number"))));
        components.add(kex("infrastructure", "DataTable", "caption", "Brokers et bases de données",
                "rows", path("/infrastructure"), "note", path("/infrastructureNote"), "columns", List.of(
                        column("kind", "Nature", "text"), column("name", "Nom", "text"),
                        column("evidence", "Fichiers qui le citent", "number"), column("first", "Premier indice", "text"))));
        if (hasKafka) {
            components.add(kex("kafka", "DataTable", "caption", "Flux Kafka par service", "rows", path("/kafka"),
                    "note", path("/kafkaNote"), "columns", KafkaFlowPresenter.serviceColumns()));
        }
        components.add(kex("flows", "DataTable", "caption", "Flux critiques reconstitués", "rows", path("/flows"),
                "note", path("/flowsNote"), "columns", List.of(column("entry", "Point d'entrée", "text"),
                        column("where", "Emplacement", "text"), column("participants", "Participants", "text"))));
        components.add(kex("diagrams", "DataTable", "caption", "Diagrammes", "rows", path("/diagrams"),
                "note", path("/diagramsNote"), "columns", fileColumns()));
        return Optional.of(new Presentation(components, model));
    }

    /** Un compte par sorte, dans l'ordre alphabétique de l'outil pour rester stable d'un appel à l'autre. */
    private static List<Map<String, Object>> kinds(JsonNode items, String direction) {
        Map<String, Integer> counts = new TreeMap<>();
        items.forEach(item -> counts.merge(textOr(item, "kind", "non précisé"), 1, Integer::sum));
        List<Map<String, Object>> rows = new ArrayList<>();
        counts.forEach((kind, count) -> rows.add(Map.of("direction", direction,
                "kind", KINDS.getOrDefault(kind, kind), "count", count)));
        return rows;
    }

    private static List<Map<String, Object>> infrastructure(JsonNode items, String kind, int max) {
        List<Map<String, Object>> rows = new ArrayList<>();
        items.forEach(item -> {
            if (!item.isObject() || rows.size() >= max) return;
            List<String> evidence = strings(item.get("evidence_files"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("kind", kind);
            row.put("name", textOr(item, "name", "—"));
            row.put("evidence", evidence.size());
            row.put("first", evidence.isEmpty() ? "—" : evidence.get(0));
            rows.add(row);
        });
        return rows;
    }

    /** Un signal se lit par ses champs connus ; sinon tel que l'outil l'a rendu, plutôt que perdu. */
    private static String signal(JsonNode item) {
        if (item.isTextual()) return item.textValue();
        String description = text(item, "description");
        if (description == null) description = text(item, "message");
        String where = text(item, "path");
        if (description != null) return where == null ? description : description + " (" + where + ")";
        return item.toString();
    }
}
