// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Le score d'une conversation, sans réseau ni modèle : ce qu'une réponse contient, combien d'appels
 * ont atteint la source. Deux mesures par catégorie : la réussite, et les appels à la source pour
 * 1000 tours — le coût que le cache doit faire baisser sans toucher à la première.
 */
public final class ConversationEvalScoring {
    private ConversationEvalScoring() {
    }

    /** Ce qu'un tour a produit : la réponse, les appels reçus par la fixture, l'erreur s'il y en a eu. */
    public record TurnObservation(String answer, int sourceCalls, String error) {
    }

    /**
     * Un tour noté. {@code stale} : la réponse ne porte pas la valeur attendue et porte une de celles
     * qui trahissent la donnée d'avant — la défaillance que la catégorie fresh existe pour attraper.
     */
    public record TurnResult(int turn, boolean passed, boolean stale, int sourceCalls, List<String> missing, String error) {
        public TurnResult {
            missing = List.copyOf(missing);
        }
    }

    public record Trial(String scenario, String category, int repetition, boolean passed, List<TurnResult> turns,
                        Integer inputTokens, Integer outputTokens, long durationMillis) {
        public Trial {
            turns = List.copyOf(turns);
        }

        public int sourceCalls() {
            return turns.stream().mapToInt(TurnResult::sourceCalls).sum();
        }

        public boolean stale() {
            return turns.stream().anyMatch(TurnResult::stale);
        }
    }

    /**
     * Agrégat d'un ensemble d'essais. {@code sourceCallsPer1000Turns} est l'unité de l'article de
     * DoorDash (coût pour 1000 requêtes), ramenée à ce qui coûte ici : un appel d'outil MCP.
     */
    public record Rates(int trials, int turns, double passRate, int staleTurns, long sourceCalls,
                        double sourceCallsPer1000Turns) {
    }

    public static TurnResult scoreTurn(int index, ConversationEvalCorpus.Turn turn, TurnObservation observed) {
        if (observed.error() != null) {
            return new TurnResult(index, false, false, observed.sourceCalls(), List.of("error"), observed.error());
        }
        String answer = fold(observed.answer());
        List<String> missing = new ArrayList<>();
        for (List<String> alternatives : turn.expect()) {
            if (alternatives.stream().noneMatch(value -> answer.contains(fold(value)))) {
                missing.add(String.join(" | ", alternatives));
            }
        }
        boolean stale = !missing.isEmpty() && turn.staleIf().stream().anyMatch(value -> answer.contains(fold(value)));
        return new TurnResult(index, missing.isEmpty(), stale, observed.sourceCalls(), missing, null);
    }

    public static Trial score(ConversationEvalCorpus.Scenario scenario, int repetition, List<TurnObservation> observed,
                              Integer inputTokens, Integer outputTokens, long durationMillis) {
        List<TurnResult> results = new ArrayList<>();
        for (int index = 0; index < scenario.turns().size(); index++) {
            // Un tour qui n'a pas eu lieu (la conversation s'est arrêtée avant) est un échec, pas un absent.
            TurnObservation turn = index < observed.size() ? observed.get(index)
                    : new TurnObservation(null, 0, "turn not reached");
            results.add(scoreTurn(index, scenario.turns().get(index), turn));
        }
        boolean passed = results.stream().allMatch(TurnResult::passed);
        return new Trial(scenario.id(), scenario.category(), repetition, passed, results, inputTokens, outputTokens,
                durationMillis);
    }

    public static Rates aggregate(List<Trial> trials) {
        int turns = trials.stream().mapToInt(trial -> trial.turns().size()).sum();
        long calls = trials.stream().mapToLong(Trial::sourceCalls).sum();
        int stale = (int) trials.stream().flatMap(trial -> trial.turns().stream()).filter(TurnResult::stale).count();
        double passRate = trials.isEmpty() ? 0 : (double) trials.stream().filter(Trial::passed).count() / trials.size();
        return new Rates(trials.size(), turns, passRate, stale, calls, turns == 0 ? 0 : 1000.0 * calls / turns);
    }

    public static Map<String, Rates> byCategory(List<Trial> trials) {
        Map<String, Rates> result = new java.util.TreeMap<>();
        trials.stream().collect(java.util.stream.Collectors.groupingBy(Trial::category))
                .forEach((category, values) -> result.put(category, aggregate(values)));
        return result;
    }

    /** Casse, accents, espaces fines et ponctuation ne décident pas d'un fait trouvé ou non. */
    static String fold(String text) {
        String plain = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return plain.toLowerCase(Locale.ROOT).replace(' ', ' ').replace(' ', ' ')
                .replace('’', '\'').replaceAll("\\s+", " ");
    }
}
