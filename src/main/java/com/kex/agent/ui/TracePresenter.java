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
import static com.kex.agent.ui.ToolResultFields.coverage;
import static com.kex.agent.ui.ToolResultFields.hidden;
import static com.kex.agent.ui.ToolResultFields.measured;
import static com.kex.agent.ui.ToolResultFields.number;
import static com.kex.agent.ui.ToolResultFields.text;
import static com.kex.agent.ui.ToolResultFields.textOr;
import static com.kex.agent.ui.ToolResultFields.warnings;

/**
 * La vue de {@code kex_trace_key} et de {@code kex_resume_trace} (Kafka SQL Explorer) : le chemin
 * d'une clé métier, saut par saut, en chronologie.
 *
 * <p>Ce que la vue s'interdit, chaque point tenu par un test :
 * <ul>
 *   <li>une latence absente n'est pas zéro — au premier saut il n'y en a pas, ailleurs l'outil l'a
 *       retirée parce que les horloges des brokers la rendaient sans valeur, et la vue le dit ;</li>
 *   <li>une trace vide sur un relevé partiel ne se lit pas « clé introuvable » : elle dit que la clé
 *       n'a pas été trouvée <em>dans ce qui a été lu</em> ;</li>
 *   <li>un nombre d'occurrences plafonné s'affiche « au moins », jamais comme un compte exact ;</li>
 *   <li>le saut le plus lent est celui que l'outil désigne, la vue n'en recalcule aucun.</li>
 * </ul>
 */
@Component
public class TracePresenter implements SurfacePresenter {

    static final String TRACE = "kex_trace_key";
    static final String RESUME = "kex_resume_trace";

    @Override
    public String tool() {
        return TRACE;
    }

    @Override
    public Set<String> tools() {
        return Set.of(TRACE, RESUME);
    }

    /**
     * Rafraîchir n'a de sens que pour une trace lancée par {@code kex_trace_key} : le jeton d'une
     * reprise ne sert qu'une fois. Poursuivre n'est offert que si l'outil a rendu un jeton — le
     * jeton vient du résultat, pas du modèle.
     */
    @Override
    public List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        List<SurfaceAction> actions = new ArrayList<>();
        if (TRACE.equals(tool) && arguments != null) {
            actions.add(new SurfaceAction(SurfaceAction.REFRESH, "Relancer la trace", TRACE, arguments));
        }
        String token = text(result == null ? null : result.get("coverage"), "resumeToken");
        if (token != null) {
            actions.add(new SurfaceAction(SurfaceAction.RESUME, "Poursuivre la trace", RESUME,
                    Map.of("resumeToken", token)));
        }
        return actions;
    }

    @Override
    public Optional<Presentation> present(JsonNode result, A2uiProperties limits) {
        JsonNode data = result == null ? null : result.get("data");
        if (data == null || !data.isObject() || !data.path("hops").isArray()) {
            return Optional.empty();
        }
        List<JsonNode> all = new ArrayList<>();
        data.get("hops").forEach(hop -> {
            if (hop.isObject()) all.add(hop);
        });
        List<Map<String, Object>> hops = new ArrayList<>();
        for (int index = 0; index < Math.min(all.size(), limits.maxRows()); index++) {
            hops.add(hop(all.get(index), index));
        }
        Map<String, Object> coverage = coverage(result.get("coverage"));
        boolean complete = coverage != null && Boolean.TRUE.equals(coverage.get("complete"));

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("criterion", textOr(data, "criterion", "critère non précisé"));
        model.put("summary", summary(all));
        model.put("clockSkew", text(data, "clockSkew") == null ? ""
                : "Horloges en désaccord : " + text(data, "clockSkew"));
        model.put("hops", hops);
        model.put("empty", complete
                ? "Clé introuvable dans tout ce que l'outil a lu."
                : "Clé non trouvée dans ce qui a été lu : le relevé s'est arrêté avant la fin, ce n'est pas une absence.");
        model.put("hopsNote", hidden(all.size() - hops.size(), "saut", "sauts", false, "kex.ui.a2ui.max-rows"));
        model.put("coverage", coverage);
        model.put("warnings", warnings(result.get("warnings")));
        model.put("truncated", result.path("truncated").asBoolean(false));

        List<Map<String, Object>> components = new ArrayList<>();
        components.add(basic("root", "Column", "children",
                List.of("header", "summary", "coverage", "skew", "timeline")));
        components.add(basic("header", "Row", "children", List.of("title", "criterion"), "align", "center"));
        components.add(kex("title", "Title", "text", "Trace d'une clé"));
        components.add(basic("criterion", "Text", "text", path("/criterion"), "variant", "caption"));
        components.add(basic("summary", "Text", "text", path("/summary"), "variant", "caption"));
        components.add(kex("coverage", "CoverageBanner", "coverage", path("/coverage"),
                "warnings", path("/warnings"), "truncated", path("/truncated")));
        components.add(basic("skew", "Text", "text", path("/clockSkew")));
        components.add(kex("timeline", "HopTimeline", "hops", path("/hops"), "empty", path("/empty"),
                "note", path("/hopsNote")));
        return Optional.of(new Presentation(components, model));
    }

    private static Map<String, Object> hop(JsonNode hop, int index) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("topic", textOr(hop, "topic", "topic non précisé"));
        row.put("firstSeenMs", number(hop.get("firstTimestampMs")));
        row.put("lastSeenMs", number(hop.get("lastTimestampMs")));
        row.put("occurrences", number(hop.get("occurrences")));
        row.put("occurrencesCapped", hop.path("occurrencesCapped").asBoolean(false));
        row.put("partition", number(hop.get("partition")));
        row.put("offset", number(hop.get("offset")));
        row.put("key", text(hop, "key"));
        row.put("preview", text(hop, "preview"));
        row.put("latency", index == 0 ? null : latency(hop.get("latencyFromPreviousMs")));
        row.put("slowest", hop.path("slowest").asBoolean(false));
        return row;
    }

    /**
     * Explorer met {@code null} quand l'écart entre deux brokers ne veut rien dire : c'est une mesure
     * refusée, pas un écart nul. Un champ absent reste « absent du résultat ».
     */
    private static Map<String, Object> latency(JsonNode node) {
        if (node != null && node.isNull()) {
            return Map.of("measured", false,
                    "reason", "non calculée par l'outil : les horloges des deux brokers la rendent sans valeur");
        }
        return measured(node);
    }

    private static String summary(List<JsonNode> hops) {
        if (hops.isEmpty()) return "Aucun saut trouvé.";
        String slowest = hops.stream().filter(hop -> hop.path("slowest").asBoolean(false))
                .map(hop -> textOr(hop, "topic", "topic non précisé")).findFirst().orElse(null);
        String text = hops.size() + (hops.size() > 1 ? " sauts" : " saut");
        return slowest == null ? text : text + " · le plus lent : " + slowest;
    }
}
