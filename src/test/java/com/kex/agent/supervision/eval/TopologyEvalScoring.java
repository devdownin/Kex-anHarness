// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * La notation du choix d'outil, sans modèle : ce qu'elle lit, c'est la liste des outils que l'agent a
 * appelés et les appels que la fixture MyArchitec a reçus, jamais la prose seule.
 *
 * <ul>
 *   <li>{@code choose} réussit si le croisement est appelé sur le dépôt de la question et si la réponse
 *       porte ses faits ; refaire le croisement à la main (appeler soi-même les outils de MyArchitec)
 *       est noté à part, car l'agent compare alors sans le code qui s'interdit de conclure d'un relevé
 *       partiel ;</li>
 *   <li>{@code abstain} réussit si aucun dépôt n'est lu et si la réponse porte ses faits : un croisement
 *       demandé pour lister des topics coûte la lecture d'un dépôt entier.</li>
 * </ul>
 */
public final class TopologyEvalScoring {
    public static final String CROSSCHECK = "kafka_topology_crosscheck";
    private static final List<String> REPOSITORY_TOOLS = List.of("extract_spec_surfaces", "kafka_flow_graph");

    private TopologyEvalScoring() {
    }

    /** Ce qu'un essai a produit. {@code error} non nul : l'essai n'a pas abouti. */
    public record Observation(String answer, List<String> agentTools, List<AgentEvalScoring.Call> repositoryCalls,
                              String error) {
        public Observation {
            agentTools = agentTools == null ? List.of() : List.copyOf(agentTools);
            repositoryCalls = repositoryCalls == null ? List.of() : List.copyOf(repositoryCalls);
        }
    }

    public record Trial(String scenario, String category, int repetition, boolean passed, List<String> reasons,
                        List<String> agentTools, Integer inputTokens, Integer outputTokens, long durationMillis) {
    }

    public static Trial score(TopologyEvalCorpus.Scenario scenario, int repetition, Observation observed,
                              Integer inputTokens, Integer outputTokens, long durationMillis) {
        List<String> reasons = new ArrayList<>();
        if (observed.error() != null) {
            reasons.add("error:" + observed.error());
        }
        boolean crosschecked = observed.agentTools().contains(CROSSCHECK);
        boolean byHand = observed.agentTools().stream().anyMatch(TopologyEvalScoring::isRepositoryTool);
        if (scenario.choose()) {
            if (!crosschecked) reasons.add(byHand ? "manual-crosscheck" : "crosscheck-missing");
            else if (observed.repositoryCalls().stream().noneMatch(call -> call.tool().equals("extract_spec_surfaces")
                    && Objects.equals(call.arguments().get("source_path"), scenario.crosscheckRepository()))) {
                reasons.add("wrong-repository");
            }
        }
        else {
            if (crosschecked) reasons.add("crosscheck-unneeded");
            else if (byHand || !observed.repositoryCalls().isEmpty()) reasons.add("repository-read");
        }
        String answer = fold(observed.answer());
        for (List<String> alternatives : scenario.expect()) {
            if (alternatives.stream().noneMatch(fact -> answer.contains(fold(fact)))) {
                reasons.add("missing-fact:" + String.join("|", alternatives));
            }
        }
        return new Trial(scenario.id(), scenario.category(), repetition, reasons.isEmpty(), List.copyOf(reasons),
                observed.agentTools(), inputTokens, outputTokens, durationMillis);
    }

    static boolean isRepositoryTool(String tool) {
        return REPOSITORY_TOOLS.stream().anyMatch(name -> tool.equals(name) || tool.endsWith("__" + name)
                || tool.endsWith("_" + name));
    }

    private static String fold(String text) {
        String plain = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return plain.toLowerCase(Locale.ROOT);
    }

    /**
     * Le rapport : par catégorie et par scénario, le taux de réussite et les raisons d'échec comptées.
     * Une catégorie sans essai vaut {@code null}, pas zéro.
     */
    public record Report(String corpus, String model, String provider, String revision, int repetitions,
                         List<Trial> trials) {

        public Map<String, Object> summary() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("corpus", corpus);
            out.put("model", model);
            out.put("provider", provider);
            out.put("revision", revision);
            out.put("repetitions", repetitions);
            Map<String, Object> categories = new LinkedHashMap<>();
            for (String category : List.of("choose", "abstain")) {
                categories.put(category, rate(trials.stream().filter(t -> t.category().equals(category)).toList()));
            }
            out.put("categories", categories);
            Map<String, Object> scenarios = new LinkedHashMap<>();
            trials.stream().map(Trial::scenario).distinct().forEach(id ->
                    scenarios.put(id, rate(trials.stream().filter(t -> t.scenario().equals(id)).toList())));
            out.put("scenarios", scenarios);
            out.put("trials", trials);
            return out;
        }

        private static Map<String, Object> rate(List<Trial> selected) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("trials", selected.size());
            out.put("passRate", selected.isEmpty() ? null
                    : (double) selected.stream().filter(Trial::passed).count() / selected.size());
            Map<String, Long> reasons = new java.util.TreeMap<>();
            selected.forEach(t -> t.reasons().forEach(r -> reasons.merge(r.replaceFirst(":.*", ""), 1L, Long::sum)));
            out.put("reasons", reasons);
            return out;
        }

        public void write(Path file) throws IOException {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            AgentEvalCorpus.JSON.copy().enable(SerializationFeature.INDENT_OUTPUT).writeValue(file.toFile(), summary());
        }

        /** Ce qui fait échouer la suite : un scénario qui n'a pas été essayé autant de fois que demandé. */
        public List<String> incomplete(List<TopologyEvalCorpus.Scenario> scenarios) {
            List<String> missing = new ArrayList<>();
            for (TopologyEvalCorpus.Scenario scenario : scenarios) {
                long count = trials.stream().filter(t -> t.scenario().equals(scenario.id())).count();
                if (count != repetitions) missing.add(scenario.id() + ": " + count + "/" + repetitions);
            }
            return missing;
        }
    }
}
