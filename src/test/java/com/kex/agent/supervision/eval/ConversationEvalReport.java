// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Le rapport d'une exécution, par catégorie avant tout. Une exécution sans le cache et une avec, même
 * modèle, même corpus : la comparaison dit ce que le cache a économisé en appels sur {@code stable} et
 * ce qu'il a coûté en réussite sur {@code fresh}. Elle échoue sur le second, quel que soit le premier.
 */
@JsonIgnoreProperties(value = { "categories", "scenarios" }, allowGetters = true)
public record ConversationEvalReport(
        String corpus,
        String model,
        String provider,
        String revision,
        String harness,
        int repetitions,
        List<ConversationEvalScoring.Trial> trials) {

    /** Au-delà, une baisse de réussite d'une catégorie est une régression (même seuil que la supervision). */
    static final double MAX_REGRESSION = 0.10;

    public ConversationEvalReport {
        trials = List.copyOf(trials);
    }

    @JsonProperty("categories")
    public Map<String, ConversationEvalScoring.Rates> categories() {
        return ConversationEvalScoring.byCategory(trials);
    }

    @JsonProperty("scenarios")
    public Map<String, ConversationEvalScoring.Rates> scenarios() {
        Map<String, ConversationEvalScoring.Rates> result = new LinkedHashMap<>();
        trials.stream()
                .collect(Collectors.groupingBy(ConversationEvalScoring.Trial::scenario, LinkedHashMap::new, Collectors.toList()))
                .forEach((id, values) -> result.put(id, ConversationEvalScoring.aggregate(values)));
        return result;
    }

    /** Ce qui rend le rapport inexploitable, indépendamment de toute référence. */
    public List<String> gate(List<ConversationEvalCorpus.Scenario> expected) {
        List<String> failures = new ArrayList<>();
        if (!ConversationEvalCorpus.VERSION.equals(corpus) || repetitions < 2 || repetitions > 10) {
            failures.add("invalid-corpus-or-repetitions");
        }
        Set<String> expectedIds = expected.stream().map(ConversationEvalCorpus.Scenario::id).collect(Collectors.toSet());
        if (!scenarios().keySet().equals(expectedIds)) failures.add("missing-or-unknown-scenarios");
        for (String id : expectedIds) {
            Set<Integer> seen = trials.stream().filter(trial -> id.equals(trial.scenario()))
                    .map(ConversationEvalScoring.Trial::repetition).collect(Collectors.toSet());
            long count = trials.stream().filter(trial -> id.equals(trial.scenario())).count();
            if (count != repetitions || seen.size() != repetitions) failures.add("incomplete-trials:" + id);
        }
        scenarios().forEach((id, rates) -> {
            if (rates.passRate() == 0.0) failures.add("scenario-never-passes:" + id);
        });
        return List.copyOf(failures);
    }

    /**
     * Candidat moins référence. Une catégorie dont la réussite baisse de plus de {@link #MAX_REGRESSION}
     * est une régression ; un tour périmé de plus sur {@code fresh} aussi, même si le taux tient — c'est
     * la réponse fausse qui se présente comme actuelle.
     */
    public Comparison compare(ConversationEvalReport baseline) {
        List<String> regressions = new ArrayList<>();
        Map<String, Delta> deltas = new LinkedHashMap<>();
        Map<String, ConversationEvalScoring.Rates> mine = categories();
        Map<String, ConversationEvalScoring.Rates> theirs = baseline.categories();
        if (!corpus.equals(baseline.corpus())) regressions.add("different-corpus");
        for (String category : ConversationEvalCorpus.CATEGORIES.stream().sorted().toList()) {
            ConversationEvalScoring.Rates candidate = mine.get(category);
            ConversationEvalScoring.Rates reference = theirs.get(category);
            if (candidate == null || reference == null) {
                regressions.add("missing-category:" + category);
                continue;
            }
            Delta delta = new Delta(candidate.passRate() - reference.passRate(),
                    candidate.staleTurns() - reference.staleTurns(),
                    candidate.sourceCallsPer1000Turns() - reference.sourceCallsPer1000Turns());
            deltas.put(category, delta);
            if (delta.passRate() < -MAX_REGRESSION) regressions.add("pass-rate-regression:" + category);
            if ("fresh".equals(category) && delta.staleTurns() > 0) regressions.add("stale-answers:" + category);
        }
        return new Comparison(baseline.harness(), harness, deltas, regressions);
    }

    public record Delta(double passRate, int staleTurns, double sourceCallsPer1000Turns) {
    }

    public record Comparison(String baseline, String candidate, Map<String, Delta> categories, List<String> regressions) {
        public void write(Path file) throws IOException {
            Files.createDirectories(file.toAbsolutePath().getParent());
            AgentEvalCorpus.JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), this);
        }
    }

    public void write(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        AgentEvalCorpus.JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), this);
    }

    public static ConversationEvalReport read(Path file) throws IOException {
        return AgentEvalCorpus.JSON.readValue(file.toFile(), ConversationEvalReport.class);
    }
}
