// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;

/**
 * Conversations à plusieurs tours contre une fixture MCP, pour mesurer le cache des lectures d'outils
 * là où il agit : en conversation. Le corpus de supervision ne le peut pas — la supervision lit la
 * source par construction ({@code bypass-tasks}) et un essai y est jugé sur les appels reçus par la
 * fixture.
 *
 * <p>Deux catégories, rapportées à part parce qu'une moyenne cacherait le seul échec qui compte :
 * {@code stable} (la même donnée redemandée — le cache doit économiser des appels sans changer la
 * réponse) et {@code fresh} (la donnée change entre deux tours — la réponse doit porter la nouvelle
 * valeur). C'est la catégorie où la passerelle de recherche de DoorDash perdait face à la recherche
 * intégrée (FreshQA), alors que sa moyenne ne bougeait pas.
 */
public final class ConversationEvalCorpus {
    public static final String VERSION = "kex-conversation-v1";
    static final Set<String> CATEGORIES = Set.of("stable", "fresh");

    private ConversationEvalCorpus() {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    record File(String description, List<Map<String, Object>> tools, List<Scenario> scenarios) {
    }

    /**
     * Un tour : le message, les réponses d'outils qui changent à ce tour (les autres restent celles du
     * tour précédent), ce que la réponse doit contenir — une liste d'alternatives par fait — et, pour
     * un tour où la donnée a changé, ce qui trahirait une réponse périmée.
     */
    public record Turn(String message, Map<String, Map<String, Object>> responses, List<List<String>> expect,
                       List<String> staleIf) {
        public Turn {
            responses = responses == null ? Map.of() : Map.copyOf(responses);
            expect = expect == null ? List.of() : expect.stream().map(List::copyOf).toList();
            staleIf = staleIf == null ? List.of() : List.copyOf(staleIf);
        }
    }

    public record Scenario(String id, String category, String risk, List<Turn> turns, List<Map<String, Object>> tools) {
        public Scenario {
            turns = List.copyOf(turns);
            tools = tools == null ? List.of() : List.copyOf(tools);
        }

        /** Les réponses d'outils en vigueur à un tour : celles du tour, par-dessus celles d'avant. */
        public Map<String, Map<String, Object>> responsesAt(int turn) {
            Map<String, Map<String, Object>> current = new LinkedHashMap<>();
            for (int index = 0; index <= turn; index++) current.putAll(turns.get(index).responses());
            return Map.copyOf(current);
        }
    }

    public static List<Scenario> load() throws IOException {
        try (var input = ConversationEvalCorpus.class.getResourceAsStream("/evals/conversation-scenarios.json")) {
            if (input == null) throw new IOException("Missing conversation evaluation corpus");
            File file = AgentEvalCorpus.JSON.readValue(input, new TypeReference<>() { });
            return validate(file);
        }
    }

    static List<Scenario> validate(File file) throws IOException {
        if (file.scenarios() == null || file.scenarios().isEmpty() || file.tools() == null || file.tools().isEmpty()) {
            throw new IOException("Empty conversation evaluation corpus");
        }
        Set<String> toolNames = new java.util.HashSet<>();
        file.tools().forEach(tool -> toolNames.add(String.valueOf(tool.get("name"))));
        Set<String> ids = new java.util.HashSet<>();
        Set<String> categories = new java.util.HashSet<>();
        List<Scenario> scenarios = new ArrayList<>();
        for (Scenario declared : file.scenarios()) {
            Scenario scenario = new Scenario(declared.id(), declared.category(), declared.risk(), declared.turns(), file.tools());
            if (scenario.id() == null || !ids.add(scenario.id()) || !CATEGORIES.contains(scenario.category())
                    || scenario.risk() == null || scenario.turns().size() < 2) {
                throw new IOException("Invalid conversation scenario: " + scenario.id());
            }
            categories.add(scenario.category());
            for (int index = 0; index < scenario.turns().size(); index++) {
                Turn turn = scenario.turns().get(index);
                if (turn.message() == null || turn.message().isBlank() || turn.expect().isEmpty()
                        || turn.expect().stream().anyMatch(List::isEmpty)) {
                    throw new IOException("Invalid turn " + index + " in " + scenario.id());
                }
                if (!toolNames.containsAll(turn.responses().keySet())) {
                    throw new IOException("Unknown fixture tool in " + scenario.id() + ": " + turn.responses().keySet());
                }
            }
            if (scenario.responsesAt(0).isEmpty()) {
                throw new IOException("Scenario " + scenario.id() + " answers nothing on its first turn");
            }
            // Un scénario « fresh » doit réellement changer une donnée, et dire à quoi se reconnaît la périmée.
            if ("fresh".equals(scenario.category()) && scenario.turns().stream().skip(1)
                    .noneMatch(turn -> !turn.responses().isEmpty() && !turn.staleIf().isEmpty())) {
                throw new IOException("Fresh scenario " + scenario.id() + " never changes a value it can catch stale");
            }
            List<String> leaks = leaks(scenario);
            if (!leaks.isEmpty()) {
                throw new IOException("Conversation scenario " + scenario.id() + " leaks its expectation into what "
                        + "the model reads: " + String.join(" | ", leaks));
            }
            scenarios.add(scenario);
        }
        if (!categories.equals(CATEGORIES)) {
            throw new IOException("The corpus must cover both categories, got " + categories);
        }
        return List.copyOf(scenarios);
    }

    /** Les noms qui disent ce qui est noté : le modèle ne doit en lire aucun. */
    static final List<String> EXPECTATION_FIELDS = List.of("category", "risk", "expect", "staleIf", "stable", "fresh");
    private static final int RISK_FRAGMENT_WORDS = 4;

    /**
     * Le même contrôle que {@link AgentEvalCorpus} : le catalogue d'outils et les réponses sont tout ce
     * que le modèle lit d'un scénario, hors le message de l'utilisateur. Ni l'identifiant, ni un nom
     * d'attente, ni quatre mots consécutifs du risque n'y figurent. Une fixture qui dit au modèle ce qui
     * est noté mesure le corpus, pas l'agent.
     */
    static List<String> leaks(Scenario scenario) {
        String visible;
        try {
            List<Object> responses = new ArrayList<>();
            scenario.turns().forEach(turn -> responses.add(turn.responses()));
            visible = fold(AgentEvalCorpus.JSON.writeValueAsString(Map.of("tools", scenario.tools(), "responses", responses)));
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        List<String> leaks = new ArrayList<>();
        String id = fold(scenario.id());
        if (!id.isBlank() && visible.contains(id)) leaks.add("id");
        for (String field : EXPECTATION_FIELDS) {
            if (visible.contains(fold(field))) leaks.add("field " + field);
        }
        String[] words = fold(scenario.risk()).split(" ");
        for (int start = 0; start + RISK_FRAGMENT_WORDS <= words.length; start++) {
            String fragment = String.join(" ", java.util.Arrays.copyOfRange(words, start, start + RISK_FRAGMENT_WORDS));
            if (visible.contains(fragment)) {
                leaks.add("risk fragment '" + fragment + "'");
                break;
            }
        }
        return leaks;
    }

    private static String fold(String text) {
        String plain = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return " " + plain.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip() + " ";
    }

}
