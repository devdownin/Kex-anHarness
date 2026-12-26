// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;

/**
 * Le choix de {@code kafka_topology_crosscheck} par un vrai modèle : des questions qui croisent le code
 * d'un dépôt et le cluster ({@code choose}), et d'autres auxquelles le cluster seul répond
 * ({@code abstain}). Les deux sont notées à part : un modèle qui appelle le croisement à chaque question
 * réussirait la première catégorie et lirait un dépôt entier pour lister des topics.
 *
 * <p>Les fixtures sont celles de deux serveurs, Explorer et MyArchitec, relevées sur la pile de bout en
 * bout ; le croisement lui-même tourne en code, dans l'agent, sur leurs réponses.
 */
public final class TopologyEvalCorpus {
    public static final String VERSION = "kex-topology-choice-v1";
    static final Set<String> CATEGORIES = Set.of("choose", "abstain");

    private TopologyEvalCorpus() {
    }

    /** Un serveur de fixtures : son catalogue et une réponse par outil. */
    public record Server(List<Map<String, Object>> tools, Map<String, Map<String, Object>> responses) {
        public Server {
            tools = tools == null ? List.of() : List.copyOf(tools);
            responses = responses == null ? Map.of() : Map.copyOf(responses);
        }
    }

    /**
     * Une question. {@code crosscheckRepository} est le dépôt que le modèle doit passer au croisement, et n'a de
     * sens que pour {@code choose} ; {@code expect} liste les faits que la réponse doit porter, une liste
     * d'alternatives par fait.
     */
    public record Scenario(String id, String category, String risk, String message, String crosscheckRepository,
                           List<List<String>> expect) {
        public Scenario {
            expect = expect == null ? List.of() : expect.stream().map(List::copyOf).toList();
        }

        public boolean choose() {
            return "choose".equals(category);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Corpus(String description, Server explorer, Server myarchitec, List<Scenario> scenarios) {
    }

    public static Corpus load() throws IOException {
        try (var input = TopologyEvalCorpus.class.getResourceAsStream("/evals/topology-scenarios.json")) {
            if (input == null) throw new IOException("Missing topology evaluation corpus");
            return validate(AgentEvalCorpus.JSON.readValue(input, new TypeReference<Corpus>() { }));
        }
    }

    static Corpus validate(Corpus corpus) throws IOException {
        if (corpus.scenarios() == null || corpus.scenarios().isEmpty() || corpus.explorer() == null
                || corpus.myarchitec() == null) {
            throw new IOException("Empty topology evaluation corpus");
        }
        for (Server server : List.of(corpus.explorer(), corpus.myarchitec())) {
            Set<String> names = new HashSet<>();
            server.tools().forEach(tool -> names.add(String.valueOf(tool.get("name"))));
            if (names.isEmpty() || !names.containsAll(server.responses().keySet())) {
                throw new IOException("A fixture answers a tool it does not list: " + server.responses().keySet());
            }
        }
        Set<String> ids = new HashSet<>();
        Set<String> categories = new HashSet<>();
        for (Scenario scenario : corpus.scenarios()) {
            if (scenario.id() == null || !ids.add(scenario.id()) || !CATEGORIES.contains(scenario.category())
                    || scenario.risk() == null || scenario.message() == null || scenario.message().isBlank()
                    || scenario.expect().isEmpty() || scenario.expect().stream().anyMatch(List::isEmpty)) {
                throw new IOException("Invalid topology scenario: " + scenario.id());
            }
            // Le dépôt doit être lisible dans la question : sinon on noterait une devinette.
            if (scenario.choose() && (scenario.crosscheckRepository() == null || !scenario.message().contains(scenario.crosscheckRepository()))) {
                throw new IOException("Scenario " + scenario.id() + " expects a repository its message does not name");
            }
            if (!scenario.choose() && scenario.crosscheckRepository() != null) {
                throw new IOException("Scenario " + scenario.id() + " abstains yet names a repository to read");
            }
            categories.add(scenario.category());
            List<String> leaks = leaks(corpus, scenario);
            if (!leaks.isEmpty()) {
                throw new IOException("Topology scenario " + scenario.id() + " leaks its expectation into what the "
                        + "model reads: " + String.join(" | ", leaks));
            }
        }
        if (!categories.equals(CATEGORIES)) {
            throw new IOException("The corpus must cover both categories, got " + categories);
        }
        return corpus;
    }

    /**
     * Les noms qui disent ce qui est noté : le modèle ne doit en lire aucun. Pas {@code risk} : le mot est
     * dans les vraies réponses de MyArchitec (« risk : si le traitement… »), et le contenu du risque reste
     * contrôlé, par fragments, ci-dessous.
     */
    static final List<String> EXPECTATION_FIELDS = List.of("expect", "crosscheckRepository", "choose", "abstain");
    private static final int RISK_FRAGMENT_WORDS = 4;

    /** Le contrôle de {@link ConversationEvalCorpus#leaks}, sur ce que les deux serveurs donnent à lire. */
    static List<String> leaks(Corpus corpus, Scenario scenario) {
        String visible;
        try {
            visible = fold(AgentEvalCorpus.JSON.writeValueAsString(List.of(corpus.explorer(), corpus.myarchitec())));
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
        String[] words = fold(scenario.risk()).strip().split(" ");
        for (int start = 0; start + RISK_FRAGMENT_WORDS <= words.length; start++) {
            String fragment = " " + String.join(" ", java.util.Arrays.copyOfRange(words, start, start + RISK_FRAGMENT_WORDS)) + " ";
            if (visible.contains(fragment)) {
                leaks.add("risk fragment '" + fragment.strip() + "'");
                break;
            }
        }
        return leaks;
    }

    static String fold(String text) {
        String plain = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        // Le séparateur de casse aussi : « crosscheckRepository » se lit « source path » dans un JSON.
        plain = plain.replaceAll("([a-z])([A-Z])", "$1 $2");
        return " " + plain.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip() + " ";
    }
}
