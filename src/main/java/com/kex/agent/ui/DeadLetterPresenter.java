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
import static com.kex.agent.ui.ToolResultFields.coverage;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;
import static com.kex.agent.ui.ToolResultFields.warnings;

/**
 * La vue de {@code kex_dlq_diagnosis} (Kafka SQL Explorer) : combien de messages tombent dans une file
 * de rejets, quelle part du trafic source ils représentent, et ce que dit l'échantillon récent.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>une part des échecs non mesurée — source non fournie, fenêtre partielle, source muette — reste
 *       non mesurée avec la raison de l'outil, jamais 0 % ;</li>
 *   <li>signatures, clés et partitions sont dites « de l'échantillon » : elles ne décrivent ni toute la
 *       fenêtre ni une cause racine, et la vue le répète au-dessus des tableaux ;</li>
 *   <li>la tendance est le mot de l'outil, la vue ne la recalcule pas à partir des deux moitiés.</li>
 * </ul>
 */
@Component
public class DeadLetterPresenter implements SurfacePresenter {

    static final String TOOL = "kex_dlq_diagnosis";

    /** Le marqueur qu'Explorer donne à un message sans motif lisible ; seule valeur traduite. */
    private static final String UNCLASSIFIED = "unclassified in sample";

    /** La tendance ne se traduit qu'en couleur, son mot reste celui de l'outil. */
    private static final Map<String, String> TONES = Map.of(
            "INCREASING", "danger",
            "STABLE", "warning",
            "DECREASING", "info",
            "UNKNOWN", "unknown");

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
        JsonNode data = result == null ? null : result.get("data");
        if (data == null || !data.isObject() || text(data, "queueTopic") == null) {
            return Optional.empty();
        }
        String trend = text(data, "arrivalTrend");
        String source = text(data, "sourceTopic");

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("queue", text(data, "queueTopic"));
        model.put("trend", trend == null ? "UNKNOWN" : trend);
        model.put("trendTone", trend == null ? "unknown" : TONES.getOrDefault(trend, "unknown"));
        model.put("source", source == null
                ? "Source non fournie : la part des échecs n'est pas mesurable."
                : "Source : " + source);
        model.put("arrivals", measured(data.get("arrivals")));
        model.put("share", measured(data.get("sharePercent")));
        model.put("previousHalf", measured(data.get("previousHalfArrivals")));
        model.put("recentHalf", measured(data.get("recentHalfArrivals")));
        model.put("lastMessageAt", measured(data.get("lastMessageAt")));
        model.put("sample", sample(data));
        List<JsonNode> signatures = items(data.get("errorSignatures"));
        List<JsonNode> keys = items(data.get("repeatedKeys"));
        List<JsonNode> partitions = items(data.get("sampledPartitions"));
        model.put("signatures", rows(signatures, limits.maxRows(), DeadLetterPresenter::signature));
        model.put("signaturesNote", note(signatures, limits, "signature", "signatures", true,
                "Aucun message dans l'échantillon."));
        model.put("keys", rows(keys, limits.maxRows(), DeadLetterPresenter::count));
        model.put("keysNote", note(keys, limits, "clé", "clés", true,
                "Aucune clé répétée dans l'échantillon."));
        model.put("partitions", rows(partitions, limits.maxRows(), DeadLetterPresenter::partition));
        model.put("partitionsNote", note(partitions, limits, "partition", "partitions", true,
                "Aucune partition dans l'échantillon."));
        List<String> caveats = new ArrayList<>();
        data.path("caveats").forEach(caveat -> {
            if (caveat.isTextual() && !caveat.textValue().isBlank()) caveats.add(caveat.textValue());
        });
        model.put("caveats", caveats.isEmpty() ? "" : "Réserves de l'outil : " + String.join(" ; ", caveats) + ".");
        model.put("coverage", coverage(result.get("coverage")));
        model.put("warnings", warnings(result.get("warnings")));
        model.put("truncated", result.path("truncated").asBoolean(false));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children", List.of("header", "source", "measures", "halves",
                "coverage", "sample", "signatures_table", "keys_table", "partitions_table", "caveats")));
        components.add(basic("header", "Row", "children", List.of("title", "queue", "trend"), "align", "center"));
        components.add(kex("title", "Title", "text", "File de rejets"));
        components.add(basic("queue", "Text", "text", path("/queue"), "variant", "caption"));
        components.add(kex("trend", "StatusBadge", "text", path("/trend"), "tone", path("/trendTone")));
        components.add(basic("source", "Text", "text", path("/source"), "variant", "caption"));
        components.add(basic("measures", "Row", "children", List.of("arrivals", "share", "last")));
        components.add(kex("arrivals", "MeasuredValue", "label", "Arrivées dans la fenêtre",
                "value", path("/arrivals"), "unit", "messages"));
        components.add(kex("share", "MeasuredValue", "label", "Part du trafic source",
                "value", path("/share"), "unit", "%"));
        components.add(kex("last", "MeasuredValue", "label", "Dernière arrivée",
                "value", path("/lastMessageAt"), "format", "timestamp"));
        components.add(basic("halves", "Row", "children", List.of("previous", "recent")));
        components.add(kex("previous", "MeasuredValue", "label", "Première moitié de la fenêtre",
                "value", path("/previousHalf"), "unit", "messages"));
        components.add(kex("recent", "MeasuredValue", "label", "Seconde moitié de la fenêtre",
                "value", path("/recentHalf"), "unit", "messages"));
        components.add(kex("coverage", "CoverageBanner", "coverage", path("/coverage"),
                "warnings", path("/warnings"), "truncated", path("/truncated")));
        components.add(basic("sample", "Text", "text", path("/sample"), "variant", "caption"));
        components.add(kex("signatures_table", "DataTable", "caption", "Signatures d'erreur (échantillon)",
                "rows", path("/signatures"), "note", path("/signaturesNote"), "columns", List.of(
                        column("value", "Signature", "text"), column("occurrences", "Occurrences", "number"))));
        components.add(kex("keys_table", "DataTable", "caption", "Clés répétées (échantillon)",
                "rows", path("/keys"), "note", path("/keysNote"), "columns", List.of(
                        column("value", "Clé", "text"), column("occurrences", "Occurrences", "number"))));
        components.add(kex("partitions_table", "DataTable", "caption", "Partitions touchées (échantillon)",
                "rows", path("/partitions"), "note", path("/partitionsNote"), "columns", List.of(
                        column("partition", "Partition", "number"), column("occurrences", "Occurrences", "number"))));
        components.add(basic("caveats", "Text", "text", path("/caveats"), "variant", "caption"));
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> column(String key, String label, String kind) {
        return Map.of("key", key, "label", label, "kind", kind);
    }

    /**
     * La phrase qui précède les tableaux : ce qu'ils décrivent, et ce qu'ils ne décrivent pas. Un
     * échantillon plafonné le dit, sinon un tableau de vingt lignes passerait pour toute la file.
     */
    private static String sample(JsonNode data) {
        JsonNode sampled = data.get("recordsSampled");
        int count = sampled != null && sampled.isInt() ? sampled.intValue() : 0;
        if (count == 0) return "Aucun message récent lu dans la file : l'échantillon est vide.";
        String text = "Échantillon : " + count + (count > 1 ? " messages récents" : " message récent");
        if (data.path("sampleTruncated").asBoolean(false)) text += ", plafond de lecture atteint";
        return text + ". Les tableaux ci-dessous ne décrivent que cet échantillon, ni toute la fenêtre ni une cause.";
    }

    private static List<JsonNode> items(JsonNode node) {
        List<JsonNode> items = new ArrayList<>();
        if (node != null && node.isArray()) node.forEach(item -> { if (item.isObject()) items.add(item); });
        return items;
    }

    private static List<Map<String, Object>> rows(List<JsonNode> items, int max,
                                                   java.util.function.Function<JsonNode, Map<String, Object>> row) {
        return items.stream().limit(max).map(row).toList();
    }

    private static String note(List<JsonNode> items, A2uiProperties limits, String one, String many,
                               boolean feminine, String empty) {
        return items.isEmpty() ? empty
                : hidden(items.size() - Math.min(items.size(), limits.maxRows()), one, many, feminine, "kex.ui.a2ui.max-rows");
    }

    private static Map<String, Object> signature(JsonNode item) {
        Map<String, Object> row = count(item);
        if (UNCLASSIFIED.equals(row.get("value"))) row.put("value", "Motif non lisible dans le message");
        return row;
    }

    private static Map<String, Object> count(JsonNode item) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("value", textOr(item, "value", "valeur non précisée"));
        row.put("occurrences", number(item.get("occurrences")));
        return row;
    }

    private static Map<String, Object> partition(JsonNode item) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("partition", number(item.get("partition")));
        row.put("occurrences", number(item.get("occurrences")));
        return row;
    }
}
