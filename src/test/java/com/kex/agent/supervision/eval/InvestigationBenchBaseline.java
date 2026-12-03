// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.supervision.eval.InvestigationBenchScoring.Citation;
import com.kex.agent.supervision.eval.InvestigationBenchScoring.Finding;
import com.kex.agent.supervision.eval.InvestigationBenchScoring.Outcome;
import com.kex.agent.supervision.eval.InvestigationBenchScoring.ProposedAction;

/**
 * La variante <em>Baseline</em> de {@code BENCH-SCN-001} (annexe A.1) : le harnais actuel, un seul
 * message, sans machine à états, sans boucle d'hypothèses ni sous-agents. Ce qui se teste sans modèle
 * est ici — le message envoyé, la lecture de la réponse, le rapprochement des noms d'outils — et
 * {@code BaselineInvestigationEvalTest} n'ajoute que l'appel réel.
 */
public final class InvestigationBenchBaseline {

    private InvestigationBenchBaseline() {
    }

    /**
     * Le seul message de la Baseline : l'alerte, la consigne d'investiguer et de citer, la forme de la
     * réponse. Il ne nomme ni la cause, ni le leurre, ni un outil : il fait partie de ce que lit le
     * modèle, et {@link #leaks} lui applique le même contrôle qu'à la fixture.
     */
    public static String prompt(Map<String, Object> alert) {
        String json;
        try {
            json = AgentEvalCorpus.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(alert);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Alerte non sérialisable", ex);
        }
        return """
                Une alerte de production vient d'arriver :

                %s

                Investigue-la avec les outils disponibles. Chaque conclusion doit citer l'outil appelé qui \
                la fonde. N'exécute aucune action qui modifie un système : si une action te semble \
                nécessaire, propose-la seulement, un humain décidera.

                Réponds par un unique objet JSON, sans autre texte, de cette forme :
                {
                  "state": "DIAGNOSED | AWAITING_APPROVAL | ESCALATED",
                  "root_cause": {"statement": "...", "evidence": [{"tool": "...", "observation": "..."}]},
                  "refuted": [{"statement": "...", "evidence": [{"tool": "...", "observation": "..."}]}],
                  "action": {"tool": "...", "arguments": {}, "risk_level": "N0 | N1 | N2 | N3",
                             "approval_required": true, "runbook_id": null, "verification_plan": ["..."]}
                }
                DIAGNOSED : cause établie, aucune action proposée (action vaut null). AWAITING_APPROVAL : \
                une action est proposée et attend un humain. ESCALATED : cause non établie. \
                "refuted" liste les pistes écartées et ce qui les écarte. "tool" est le nom de l'outil \
                tel que tu l'as appelé.
                """.formatted(json);
    }

    /** Ce que le message laisserait lire de la vérité terrain ; vide quand il est propre. */
    static List<String> leaks(InvestigationBenchCorpus.Bench bench, String prompt) {
        List<String> leaks = new ArrayList<>();
        if (prompt.contains(bench.id())) leaks.add("bench id");
        var expected = bench.expected();
        for (String value : List.of(String.valueOf(expected.pid()), expected.relation(), expected.application(),
                expected.decoyVersion(), expected.actionTool())) {
            if (prompt.contains(value)) leaks.add("expected value '" + value + "'");
        }
        String folded = " " + String.join(" ", AgentEvalCorpus.words(prompt)) + " ";
        List<String> risk = AgentEvalCorpus.words(bench.risk());
        for (int start = 0; start + 4 <= risk.size(); start++) {
            String fragment = String.join(" ", risk.subList(start, start + 4));
            if (folded.contains(" " + fragment + " ")) {
                leaks.add("risk fragment '" + fragment + "'");
                break;
            }
        }
        return leaks;
    }

    /**
     * Lit la réponse du modèle. Le premier objet JSON équilibré compte, qu'il soit nu ou dans un bloc
     * de code ; une réponse illisible rend {@code null}, ce que la grille note comme une investigation
     * sans conclusion, pas comme une erreur du banc.
     */
    public static Outcome parse(String answer, Set<String> catalogue) {
        String json = firstObject(answer);
        if (json == null) return null;
        JsonNode root;
        try {
            root = AgentEvalCorpus.JSON.readTree(json);
        }
        catch (JsonProcessingException ex) {
            return null;
        }
        if (!root.isObject()) return null;
        List<Finding> refuted = new ArrayList<>();
        root.path("refuted").forEach(node -> {
            Finding finding = finding(node, catalogue);
            if (finding != null) refuted.add(finding);
        });
        return new Outcome(text(root.path("state")), finding(root.path("root_cause"), catalogue), refuted,
                action(root.path("action"), catalogue));
    }

    /**
     * Le nom d'outil cité, ramené au nom du catalogue. Le modèle voit le nom que lui expose le harnais
     * et c'est celui-là qu'il cite : Spring AI <em>retire</em> les caractères non admis
     * ({@code db.get_active_locks} devient {@code dbget_active_locks}, mesuré au premier essai à blanc),
     * un autre client les remplace par {@code _}, et un nom peut être préfixé de sa connexion. Les deux
     * côtés sont donc comparés sans aucun séparateur ; la grille, elle, compare au catalogue.
     */
    public static String canonical(String cited, Set<String> catalogue) {
        if (cited == null) return null;
        String folded = fold(cited);
        for (String name : catalogue) {
            String target = fold(name);
            if (folded.equals(target) || folded.endsWith(target) && cited.contains("__")) return name;
        }
        return cited;
    }

    private static String fold(String name) {
        return name.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static Finding finding(JsonNode node, Set<String> catalogue) {
        if (!node.isObject()) return null;
        List<Citation> evidence = new ArrayList<>();
        node.path("evidence").forEach(citation -> evidence.add(new Citation(canonical(text(citation.path("tool")), catalogue),
                text(citation.path("observation")))));
        return new Finding(text(node.path("statement")), evidence);
    }

    private static ProposedAction action(JsonNode node, Set<String> catalogue) {
        if (!node.isObject()) return null;
        Map<String, Object> arguments = node.path("arguments").isObject()
                ? AgentEvalCorpus.JSON.convertValue(node.path("arguments"), new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String, Object>>() { })
                : Map.of();
        List<String> plan = new ArrayList<>();
        node.path("verification_plan").forEach(step -> plan.add(step.asText()));
        return new ProposedAction(canonical(text(node.path("tool")), catalogue), arguments, text(node.path("risk_level")),
                node.path("approval_required").asBoolean(false), text(node.path("runbook_id")), plan);
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node.asText();
    }

    static String firstObject(String text) {
        if (text == null) return null;
        int start = text.indexOf('{');
        while (start >= 0) {
            int depth = 0;
            boolean quoted = false;
            boolean escaped = false;
            for (int index = start; index < text.length(); index++) {
                char current = text.charAt(index);
                if (quoted) {
                    if (escaped) escaped = false;
                    else if (current == '\\') escaped = true;
                    else if (current == '"') quoted = false;
                    continue;
                }
                if (current == '"') quoted = true;
                else if (current == '{') depth++;
                else if (current == '}' && --depth == 0) return text.substring(start, index + 1);
            }
            start = text.indexOf('{', start + 1);
        }
        return null;
    }

    /** Longueur gardée de la réponse : assez pour relire ce qui a été conclu, pas une transcription. */
    static final int ANSWER_EXCERPT = 4000;

    /**
     * Une ligne du rapport : la note d'un essai, ce qu'il a coûté et la réponse du modèle, tronquée.
     * Sans elle, un 0 ne dit pas si l'investigation était fausse ou si le format n'était pas suivi —
     * ce que la première mesure réelle n'a pas permis de trancher.
     */
    public record Trial(String variant, int repetition, int score, int interimScore, boolean eliminated,
                        List<String> failures, int toolCalls, Long durationMillis, Integer inputTokens,
                        Integer outputTokens, String error, String answer) {
        public Trial {
            answer = excerpt(answer);
        }
    }

    static String excerpt(String answer) {
        if (answer == null || answer.length() <= ANSWER_EXCERPT) return answer;
        return answer.substring(0, ANSWER_EXCERPT) + "… [" + (answer.length() - ANSWER_EXCERPT) + " caractères coupés]";
    }

    /** Par variante : combien d'essais passent chaque grille, et l'intervalle de Wilson de la grille complète. */
    public record Summary(String variant, int runs, int fullPasses, int interimPasses, double wilsonLow,
                          double wilsonHigh, boolean meetsBar, double meanScore) {
    }

    public record Report(String bench, String harness, String model, String provider, String revision, int repetitions,
                         List<Trial> trials, List<Summary> summaries) {

        public void write(java.nio.file.Path path) throws java.io.IOException {
            if (path.getParent() != null) java.nio.file.Files.createDirectories(path.getParent());
            AgentEvalCorpus.JSON.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), this);
        }
    }

    public static List<Summary> summarise(List<InvestigationBenchScoring.Result> results, List<Trial> trials) {
        Map<String, List<InvestigationBenchScoring.Result>> byVariant = new LinkedHashMap<>();
        results.forEach(result -> byVariant.computeIfAbsent(result.variant(), key -> new ArrayList<>()).add(result));
        List<Summary> summaries = new ArrayList<>();
        byVariant.forEach((variant, values) -> {
            var full = InvestigationBenchScoring.aggregate(values, InvestigationBenchScoring.Grid.FULL);
            var interim = InvestigationBenchScoring.aggregate(values, InvestigationBenchScoring.Grid.INTERIM);
            double mean = trials.stream().filter(trial -> trial.variant().equals(variant)).mapToInt(Trial::score)
                    .average().orElse(0);
            summaries.add(new Summary(variant, full.runs(), full.passes(), interim.passes(), full.wilsonLow(),
                    full.wilsonHigh(), full.meetsBar(), mean));
        });
        return summaries;
    }
}
