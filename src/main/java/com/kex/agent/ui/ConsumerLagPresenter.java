// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import static com.kex.agent.ui.A2ui.basic;
import static com.kex.agent.ui.A2ui.kex;
import static com.kex.agent.ui.A2ui.path;

/**
 * La vue de {@code kex_consumer_lag} (Kafka SQL Explorer) : qui lit le topic, avec quel retard, et
 * si c'est un problème.
 *
 * <p>Trois règles, chacune tenue par un test :
 * <ul>
 *   <li>une mesure ({@code recordLag}, {@code lagMs}, {@code members}, {@code committedOffset}) est
 *       recopiée avec son statut : non mesurée, elle reste non mesurée avec la raison donnée par
 *       l'outil — et absente du résultat, elle devient non mesurée, jamais zéro ;</li>
 *   <li>le verdict est celui de l'outil, recopié tel quel : la vue n'en recalcule aucun à partir des
 *       chiffres, comme la description de l'outil le demande ;</li>
 *   <li>la couverture et les avertissements accompagnent toujours le tableau : un relevé partiel ne
 *       prouve pas une absence.</li>
 * </ul>
 */
@Component
public class ConsumerLagPresenter implements SurfacePresenter {

    static final String TOOL = "kex_consumer_lag";

    /** Le verdict ne se traduit qu'en couleur, son mot reste celui de l'outil. */
    private static final Map<String, String> TONES = Map.of(
            "CAUGHT_UP", "ok",
            "BEHIND", "info",
            "STALLED", "danger",
            "PARTIAL", "warning",
            "AHEAD", "warning",
            "UNKNOWN", "unknown");

    /** Ordre de lecture : ce qui demande une action d'abord. */
    private static final List<String> TONE_ORDER = List.of("danger", "warning", "unknown", "info", "ok");

    private static final List<String> COVERAGE_FIELDS = List.of("topicsRequested", "topicsScanned",
            "topicsNotReached", "recordsScanned", "elapsedMs", "stopReason", "windowStart", "windowEnd");

    @Override
    public String tool() {
        return TOOL;
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode data = result == null ? null : result.get("data");
        if (data == null || !data.isObject() || !data.path("groups").isArray()) {
            return Optional.empty();
        }
        List<Map<String, Object>> groups = new ArrayList<>();
        List<Map<String, Object>> details = new ArrayList<>();
        List<JsonNode> sorted = new ArrayList<>();
        data.get("groups").forEach(group -> {
            if (group.isObject()) sorted.add(group);
        });
        sorted.sort(Comparator.comparingInt((JsonNode group) -> TONE_ORDER.indexOf(tone(text(group, "verdict"))))
                .thenComparing(group -> group.get("recordLag"), ConsumerLagPresenter::largestFirst));
        for (JsonNode group : sorted) {
            if (groups.size() < limits.maxRows()) groups.add(group(group));
            if (details.size() < limits.maxTables() && group.path("partitions").isArray()
                    && !group.get("partitions").isEmpty()) {
                details.add(detail(group, limits.maxRows()));
            }
        }
        long withPartitions = sorted.stream()
                .filter(group -> group.path("partitions").isArray() && !group.get("partitions").isEmpty()).count();

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("topic", textOr(data, "topic", "topic non précisé"));
        String worst = text(data, "worstVerdict");
        model.put("worstVerdict", worst == null ? "UNKNOWN" : worst);
        model.put("worstTone", tone(worst));
        model.put("summary", summary(data, sorted.size()));
        model.put("groups", groups);
        model.put("groupsNote", hidden(sorted.size() - groups.size(), "groupe", "groupes", false, "kex.ui.a2ui.max-rows"));
        model.put("details", details);
        model.put("detailsNote", hidden(withPartitions - details.size(), "détail de partitions",
                "détails de partitions", false, "kex.ui.a2ui.max-tables"));
        model.put("coverage", coverage(result.get("coverage")));
        model.put("warnings", warnings(result.get("warnings")));
        model.put("truncated", result.path("truncated").asBoolean(false));

        List<Map<String, Object>> components = new ArrayList<>();
        List<String> children = new ArrayList<>(List.of("header", "summary"));
        components.add(basic("header", "Row", "children", List.of("title", "topic", "worst"), "align", "center"));
        components.add(kex("title", "Title", "text", "Retard des consommateurs"));
        components.add(basic("topic", "Text", "text", path("/topic"), "variant", "caption"));
        components.add(kex("worst", "StatusBadge", "text", path("/worstVerdict"), "tone", path("/worstTone")));
        components.add(basic("summary", "Text", "text", path("/summary"), "variant", "caption"));
        if (sorted.size() == 1) {
            // Un seul groupe : la question était le plus souvent « où en est ce groupe ? ».
            model.put("single", Map.of("recordLag", measured(sorted.get(0).get("recordLag")),
                    "lagMs", measured(sorted.get(0).get("lagMs"))));
            children.add("single");
            components.add(basic("single", "Row", "children", List.of("single_lag", "single_age")));
            components.add(kex("single_lag", "MeasuredValue", "label", "Retard",
                    "value", path("/single/recordLag"), "unit", "messages"));
            components.add(kex("single_age", "MeasuredValue", "label", "Âge du plus ancien message en attente",
                    "value", path("/single/lagMs"), "format", "duration"));
        }
        children.addAll(List.of("coverage", "groups_table", "details", "details_note"));
        components.add(kex("coverage", "CoverageBanner", "coverage", path("/coverage"),
                "warnings", path("/warnings"), "truncated", path("/truncated")));
        components.add(kex("groups_table", "DataTable", "caption", "Groupes de consommateurs",
                "rows", path("/groups"), "note", path("/groupsNote"), "columns", GROUP_COLUMNS));
        components.add(basic("details", "Column", "children", Map.of("path", "/details", "componentId", "detail_card")));
        components.add(basic("detail_card", "Card", "child", "detail_table"));
        components.add(kex("detail_table", "DataTable", "caption", path("title"), "rows", path("rows"),
                "note", path("note"), "columns", PARTITION_COLUMNS));
        components.add(basic("details_note", "Text", "text", path("/detailsNote"), "variant", "caption"));
        components.add(0, basic("root", "Column", "children", children));
        return Optional.of(new Presentation(components, model));
    }

    private static final List<Map<String, Object>> GROUP_COLUMNS = List.of(
            column("groupId", "Groupe", "text"),
            Map.of("key", "verdict", "label", "Verdict", "kind", "badge", "toneKey", "tone"),
            column("state", "État", "text"),
            column("members", "Membres", "measured"),
            column("recordLag", "Retard (messages)", "measured"),
            Map.of("key", "lagMs", "label", "Âge", "kind", "measured", "format", "duration"),
            column("partitionsWithoutCommit", "Partitions sans commit", "number"),
            column("note", "Explication", "text"));

    private static final List<Map<String, Object>> PARTITION_COLUMNS = List.of(
            column("partition", "Partition", "number"),
            column("committedOffset", "Offset validé", "measured"),
            column("endOffset", "Fin du log", "number"),
            column("recordLag", "Retard (messages)", "measured"),
            Map.of("key", "lagMs", "label", "Âge", "kind", "measured", "format", "duration"),
            column("assignedTo", "Assignée à", "text"));

    private static Map<String, Object> column(String key, String label, String kind) {
        return Map.of("key", key, "label", label, "kind", kind);
    }

    private static Map<String, Object> group(JsonNode group) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("groupId", textOr(group, "groupId", "groupe sans nom"));
        String verdict = text(group, "verdict");
        row.put("verdict", verdict == null ? "UNKNOWN" : verdict);
        row.put("tone", tone(verdict));
        row.put("state", text(group, "state"));
        row.put("members", measured(group.get("members")));
        row.put("recordLag", measured(group.get("recordLag")));
        row.put("lagMs", measured(group.get("lagMs")));
        row.put("partitionsWithoutCommit", number(group.get("partitionsWithoutCommit")));
        // Une erreur de lecture prime sur l'explication : c'est elle qui dit pourquoi tout manque.
        String error = text(group, "error");
        row.put("note", error != null ? "Lecture impossible : " + error : text(group, "explanation"));
        return row;
    }

    private static Map<String, Object> detail(JsonNode group, int maxRows) {
        List<JsonNode> partitions = new ArrayList<>();
        group.get("partitions").forEach(partition -> {
            if (partition.isObject()) partitions.add(partition);
        });
        partitions.sort(Comparator.comparing(partition -> partition.get("recordLag"), ConsumerLagPresenter::largestFirst));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode partition : partitions.subList(0, Math.min(maxRows, partitions.size()))) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("partition", number(partition.get("partition")));
            row.put("committedOffset", measured(partition.get("committedOffset")));
            row.put("endOffset", number(partition.get("endOffset")));
            row.put("recordLag", measured(partition.get("recordLag")));
            row.put("lagMs", measured(partition.get("lagMs")));
            row.put("assignedTo", text(partition, "assignedTo"));
            rows.add(row);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("title", "Partitions de " + textOr(group, "groupId", "groupe sans nom"));
        detail.put("rows", rows);
        detail.put("note", hidden(partitions.size() - rows.size(), "partition", "partitions", true, "kex.ui.a2ui.max-rows"));
        return detail;
    }

    /**
     * Une mesure telle que l'outil l'a rendue. Un nombre nu est accepté comme mesuré (une version
     * antérieure du contrat) ; tout le reste — champ absent, {@code null}, objet sans statut — est
     * non mesuré, avec une raison qui dit que la valeur manquait.
     */
    static Map<String, Object> measured(JsonNode node) {
        if (node != null && node.isNumber()) {
            return Map.of("measured", true, "value", node.numberValue());
        }
        if (node != null && node.isObject() && node.path("measured").isBoolean()) {
            JsonNode value = node.get("value");
            if (node.get("measured").booleanValue() && value != null && value.isNumber()) {
                return Map.of("measured", true, "value", value.numberValue());
            }
            if (!node.get("measured").booleanValue()) {
                String reason = node.path("reason").isTextual() && !node.get("reason").textValue().isBlank()
                        ? node.get("reason").textValue() : "raison non donnée par l'outil";
                return Map.of("measured", false, "reason", reason);
            }
        }
        return Map.of("measured", false, "reason", "absent du résultat de l'outil");
    }

    /** Le plus grand retard d'abord ; une mesure absente après toutes les mesures, sans rang inventé. */
    private static int largestFirst(JsonNode left, JsonNode right) {
        Double a = value(left);
        Double b = value(right);
        if (a == null || b == null) return a == null ? (b == null ? 0 : 1) : -1;
        return Double.compare(b, a);
    }

    private static Double value(JsonNode node) {
        Map<String, Object> measured = measured(node);
        return Boolean.TRUE.equals(measured.get("measured")) ? ((Number) measured.get("value")).doubleValue() : null;
    }

    /**
     * Les champs d'Explorer recopiés, plus les deux que la console lit ({@code complete},
     * {@code notReached}). Complet se décide comme Explorer le décide ({@code Coverage.complete()},
     * non sérialisé) : sur {@code EXHAUSTED}, et rien d'autre — avec en plus aucune source non lue.
     */
    private static Map<String, Object> coverage(JsonNode node) {
        if (node == null || !node.isObject()) return null;
        Map<String, Object> coverage = new LinkedHashMap<>();
        List<String> notReached = new ArrayList<>();
        node.path("topicsNotReached").forEach(name -> { if (name.isTextual()) notReached.add(name.textValue()); });
        coverage.put("complete", "EXHAUSTED".equals(text(node, "stopReason")) && notReached.isEmpty());
        coverage.put("notReached", notReached);
        for (String field : COVERAGE_FIELDS) {
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) continue;
            if (value.isNumber()) coverage.put(field, value.numberValue());
            else if (value.isTextual()) coverage.put(field, value.textValue());
            else if (value.isArray()) {
                List<String> names = new ArrayList<>();
                value.forEach(name -> { if (name.isTextual()) names.add(name.textValue()); });
                coverage.put(field, names);
            }
        }
        return coverage;
    }

    private static List<Map<String, Object>> warnings(JsonNode node) {
        List<Map<String, Object>> warnings = new ArrayList<>();
        if (node == null || !node.isArray()) return warnings;
        node.forEach(warning -> {
            String message = text(warning, "message");
            if (message == null) return;
            Map<String, Object> copy = new LinkedHashMap<>();
            copy.put("severity", textOr(warning, "severity", "INFO"));
            copy.put("code", text(warning, "code"));
            copy.put("message", message);
            warnings.add(copy);
        });
        return warnings;
    }

    private static String summary(JsonNode data, int listed) {
        JsonNode examined = data.get("groupsExamined");
        JsonNode eligible = data.get("groupsEligible");
        JsonNode cluster = data.get("groupsInCluster");
        StringBuilder text = new StringBuilder();
        int count = examined != null && examined.isInt() ? examined.intValue() : listed;
        text.append(count).append(count > 1 ? " groupes examinés" : " groupe examiné");
        if (eligible != null && eligible.isInt()) text.append(" sur ").append(eligible.intValue()).append(" lisant ce topic");
        if (cluster != null && cluster.isInt()) text.append(" (").append(cluster.intValue()).append(" dans le cluster)");
        return text.toString();
    }

    private static String hidden(long count, String one, String many, boolean feminine, String property) {
        return count <= 0 ? "" : count + " " + (count > 1 ? many : one) + " non affiché" + (feminine ? "e" : "")
                + (count > 1 ? "s" : "") + " (plafond " + property + ")";
    }

    private static String tone(String verdict) {
        return verdict == null ? "unknown" : TONES.getOrDefault(verdict, "unknown");
    }

    private static Number number(JsonNode node) {
        return node != null && node.isNumber() ? node.numberValue() : null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }

    private static String textOr(JsonNode node, String field, String fallback) {
        String value = text(node, field);
        return value == null ? fallback : value;
    }
}
