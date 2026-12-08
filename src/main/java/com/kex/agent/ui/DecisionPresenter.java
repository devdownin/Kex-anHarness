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
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;

/**
 * La vue de {@code pending_decisions} : une carte par décision qui attend un humain, et un lien pour
 * l'examiner dans la Control Center. Voir {@code docs/A2UI-SUPERVISION-SCOPE.md}.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>trancher — aucun bouton d'écriture ; le seul bouton est un lien vers la décision, dont
 *       l'identifiant vient du résultat de l'outil, donc du serveur ;</li>
 *   <li>présenter une affirmation comme une mesure — une observation sans outil cité le dit ;</li>
 *   <li>inventer une valeur — une confiance ou une expiration absente reste non mesurée.</li>
 * </ul>
 */
@Component
public class DecisionPresenter implements SurfacePresenter {

    static final String TOOL = "pending_decisions";

    /** Action traitée par la page : elle ouvre une adresse, n'envoie aucune requête au serveur. */
    static final String OPEN = "open_decision";

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode data = result == null ? null : result.get("data");
        if (data == null || !data.isObject() || !data.path("decisions").isArray()) {
            return Optional.empty();
        }
        List<Map<String, Object>> decisions = new ArrayList<>();
        int listed = 0;
        for (JsonNode decision : data.get("decisions")) {
            if (!decision.isObject() || text(decision, "id") == null) continue;
            listed++;
            if (decisions.size() < limits.maxTables()) decisions.add(decision(decision, limits.maxRows()));
        }
        int pending = data.path("pending").isInt() ? data.get("pending").intValue() : listed;

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("summary", pending == 0 ? "Aucune décision n'attend de validation."
                : pending + (pending > 1 ? " décisions attendent" : " décision attend") + " une validation humaine."
                + " Elles se tranchent dans la Control Center, pas ici.");
        model.put("decisions", decisions);
        model.put("note", hidden(pending - decisions.size(), "décision", "décisions", true,
                "kex.ui.a2ui.max-tables"));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("title", "summary", "list", "note")));
        components.add(kex("title", "Title", "text", "Décisions en attente"));
        components.add(basic("summary", "Text", "text", path("/summary"), "variant", "caption"));
        components.add(basic("list", "Column", "children", Map.of("path", "/decisions", "componentId", "card")));
        components.add(basic("note", "Text", "text", path("/note"), "variant", "caption"));
        components.add(basic("card", "Card", "child", "body"));
        components.add(basic("body", "Column", "children",
                List.of("head", "action", "impact", "measures", "observations", "call", "highlights", "arguments",
                        "simulation", "open")));
        components.add(basic("head", "Row", "children", List.of("process", "capability"), "align", "center"));
        components.add(kex("process", "Title", "text", path("processName")));
        components.add(kex("capability", "StatusBadge", "text", path("capability"), "tone", "warning"));
        components.add(basic("action", "Text", "text", path("action")));
        components.add(basic("impact", "Text", "text", path("impact"), "variant", "caption"));
        components.add(basic("measures", "Row", "children", List.of("confidence", "expires")));
        components.add(kex("confidence", "MeasuredValue", "label", "Confiance du modèle",
                "value", path("confidence"), "unit", "%"));
        components.add(kex("expires", "MeasuredValue", "label", "Expire le",
                "value", path("expiresAt"), "format", "timestamp"));
        components.add(kex("observations", "DataTable", "caption", "Observations", "rows", path("observations"),
                "note", path("observationsNote"), "columns", List.of(
                        column("label", "Observation"), column("value", "Valeur"), column("source", "Source"))));
        components.add(basic("call", "Text", "text", path("call")));
        components.add(kex("highlights", "DataTable", "caption", "Ce que l'appel engage", "rows", path("highlights"),
                "note", path("highlightsNote"), "columns", List.of(column("label", "Point"),
                        Map.of("key", "value", "label", "Valeur", "kind", "badge", "toneKey", "tone"))));
        components.add(kex("arguments", "DataTable", "caption", "Arguments qui partiront, que l'humain approuve",
                "rows", path("arguments"), "note", path("argumentsNote"), "columns", List.of(
                        column("key", "Argument"), column("value", "Valeur"), column("origin", "Origine"))));
        components.add(kex("simulation", "DataTable", "caption", "Simulation", "rows", path("simulation"),
                "note", path("simulationNote"), "columns", List.of(column("key", "Mesure"), column("value", "Valeur"))));
        components.add(basic("open", "Button", "child", "open_label", "variant", "borderless",
                "action", Map.of("event", Map.of("name", OPEN, "context", Map.of("decisionId", path("id"))))));
        components.add(basic("open_label", "Text", "text", "Examiner dans la Control Center"));
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> column(String key, String label) {
        return Map.of("key", key, "label", label, "kind", "text");
    }

    private static Map<String, Object> decision(JsonNode decision, int maxRows) {
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("id", text(decision, "id"));
        card.put("processName", textOr(decision, "processName", textOr(decision, "processId", "processus non précisé")));
        card.put("capability", textOr(decision, "capability", "UNKNOWN"));
        card.put("action", "Action proposée : " + textOr(decision, "action", "non précisée"));
        card.put("impact", "Impact estimé : " + textOr(decision, "estimatedImpact", "non précisé"));
        card.put("confidence", confidence(decision.get("confidence")));
        card.put("expiresAt", decision.path("expiresAt").isNumber()
                ? Map.of("measured", true, "value", decision.get("expiresAt").numberValue())
                : Map.of("measured", false, "reason", "aucune expiration rendue par l'outil"));

        List<Map<String, Object>> observations = new ArrayList<>();
        decision.path("observations").forEach(observation -> {
            if (!observation.isObject() || observations.size() >= maxRows) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", textOr(observation, "label", "observation sans libellé"));
            row.put("value", textOr(observation, "value", "valeur non précisée"));
            String tool = text(observation, "tool");
            // Une anomalie sans outil cité n'est qu'une affirmation : la vue ne la range pas parmi les mesures.
            row.put("source", tool == null ? "affirmation, aucun outil cité" : tool);
            observations.add(row);
        });
        int observed = decision.path("observations").size();
        card.put("observations", observations);
        card.put("observationsNote", observed == 0 ? "Aucune observation jointe à la décision."
                : hidden(observed - observations.size(), "observation", "observations", true, "kex.ui.a2ui.max-rows"));

        planned(card, decision.get("plannedCall"), decision.get("actionArguments"), maxRows);
        List<Map<String, Object>> simulation = pairs(decision.get("simulation"), maxRows);
        card.put("simulation", simulation);
        card.put("simulationNote", decision.path("simulation").isObject() ? ""
                : "Aucune simulation prévue pour cette action.");
        return card;
    }

    /**
     * L'appel exact, tel que l'exécution le construira : sans lui, la carte ne montrerait que ce que
     * le modèle a proposé, alors que les arguments fixes de la liaison l'emportent sur eux.
     */
    private static void planned(Map<String, Object> card, JsonNode call, JsonNode proposed, int maxRows) {
        List<Map<String, Object>> highlights = new ArrayList<>();
        List<Map<String, Object>> arguments = new ArrayList<>();
        if (call == null || !call.isObject()) {
            card.put("call", "Aucun outil MCP lié à cette capacité : seuls les arguments proposés sont connus.");
            if (proposed != null && proposed.isObject()) {
                proposed.properties().forEach(entry -> {
                    if (arguments.size() < maxRows) arguments.add(Map.of("key", entry.getKey(),
                            "value", value(entry.getValue()), "origin", "proposé par le modèle"));
                });
            }
        }
        else {
            String risk = text(call, "risk");
            card.put("call", "Appel : " + textOr(call, "tool", "outil non précisé") + " sur la connexion "
                    + textOr(call, "connection", "non précisée")
                    + (call.path("governedOnly").asBoolean(false) ? " — outil réservé aux actions approuvées" : "")
                    + " · niveau " + (risk == null ? "non déclaré" : risk) + ".");
            call.path("highlights").forEach(line -> {
                if (!line.isObject() || highlights.size() >= maxRows) return;
                boolean warning = line.path("warning").asBoolean(false);
                highlights.add(Map.of("label", textOr(line, "label", "—"), "value", textOr(line, "value", "—"),
                        "tone", warning ? "warning" : "info"));
            });
            call.path("arguments").forEach(argument -> {
                if (!argument.isObject() || arguments.size() >= maxRows) return;
                arguments.add(Map.of("key", textOr(argument, "name", "—"),
                        "value", value(argument.get("value")), "origin", textOr(argument, "origin", "—")));
            });
        }
        card.put("highlights", highlights);
        card.put("highlightsNote", "");
        card.put("arguments", arguments);
        card.put("argumentsNote", arguments.isEmpty() ? "Aucun argument : l'action n'en demande pas." : "");
    }

    private static String value(JsonNode value) {
        if (value == null || value.isNull()) return "null";
        return value.isValueNode() ? value.asText() : value.toString();
    }

    /** La confiance du modèle, de 0 à 1, affichée en pourcentage ; absente, elle n'est pas 0 %. */
    private static Map<String, Object> confidence(JsonNode node) {
        if (node == null || !node.isNumber() || !Double.isFinite(node.doubleValue())) {
            return Map.of("measured", false, "reason", "confiance absente du résultat de l'outil");
        }
        return Map.of("measured", true, "value", (int) Math.round(node.doubleValue() * 100));
    }

    /** Clé → valeur, dans l'ordre rendu ; une valeur composée se lit en JSON plutôt que d'être perdue. */
    private static List<Map<String, Object>> pairs(JsonNode node, int maxRows) {
        List<Map<String, Object>> rows = new ArrayList<>();
        if (node == null || !node.isObject()) return rows;
        node.properties().forEach(entry -> {
            if (rows.size() >= maxRows) return;
            JsonNode value = entry.getValue();
            rows.add(Map.of("key", entry.getKey(),
                    "value", value.isValueNode() ? value.asText() : value.toString()));
        });
        return rows;
    }
}
