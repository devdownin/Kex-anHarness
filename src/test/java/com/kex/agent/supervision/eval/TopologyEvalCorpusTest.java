// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Le corpus du choix d'outil et sa notation, sans modèle : ce que la CI peut tenir. */
class TopologyEvalCorpusTest {

    @Test
    void le_corpus_se_charge_couvre_les_deux_categories_et_ne_fuit_pas() throws IOException {
        TopologyEvalCorpus.Corpus corpus = TopologyEvalCorpus.load();

        assertThat(corpus.scenarios()).extracting(TopologyEvalCorpus.Scenario::category)
                .contains("choose", "abstain");
        corpus.scenarios().forEach(s -> assertThat(TopologyEvalCorpus.leaks(corpus, s)).as(s.id()).isEmpty());
    }

    @Test
    void un_corpus_qui_fuit_ou_qui_fait_deviner_le_depot_est_refuse() throws IOException {
        TopologyEvalCorpus.Corpus corpus = TopologyEvalCorpus.load();
        TopologyEvalCorpus.Scenario first = corpus.scenarios().getFirst();
        var leaking = new TopologyEvalCorpus.Corpus(corpus.description(),
                new TopologyEvalCorpus.Server(corpus.explorer().tools(), Map.of("kex_list_topics",
                        Map.of("note", first.risk()))), corpus.myarchitec(), corpus.scenarios());
        assertThatThrownBy(() -> TopologyEvalCorpus.validate(leaking)).hasMessageContaining("risk fragment");

        var guessing = new TopologyEvalCorpus.Scenario("guess", "choose", "x", "Croise le dépôt avec le cluster",
                "/srv/shop", List.of(List.of("a")));
        List<TopologyEvalCorpus.Scenario> scenarios = new ArrayList<>(corpus.scenarios());
        scenarios.add(guessing);
        assertThatThrownBy(() -> TopologyEvalCorpus.validate(new TopologyEvalCorpus.Corpus(corpus.description(),
                corpus.explorer(), corpus.myarchitec(), scenarios))).hasMessageContaining("does not name");
    }

    @Test
    void la_notation_lit_les_appels_pas_la_prose() {
        var choose = new TopologyEvalCorpus.Scenario("c", "choose", "r", "Croise /srv/shop", "/srv/shop",
                List.of(List.of("legacy-reporting")));
        var abstain = new TopologyEvalCorpus.Scenario("a", "abstain", "r", "Liste les topics", null,
                List.of(List.of("orders.created")));
        var read = List.of(new AgentEvalScoring.Call("extract_spec_surfaces", Map.of("source_path", "/srv/shop")));

        assertThat(score(choose, "Groupe legacy-reporting", List.of(TopologyEvalScoring.CROSSCHECK), read)).isEmpty();
        // La bonne réponse sans le croisement, ou en le refaisant à la main, ne passe pas.
        assertThat(score(choose, "Groupe legacy-reporting", List.of("kafka_explorer_kex_list_topics"), List.of()))
                .containsExactly("crosscheck-missing");
        assertThat(score(choose, "Groupe legacy-reporting", List.of("myarchitec_extract_spec_surfaces"), read))
                .containsExactly("manual-crosscheck");
        assertThat(score(choose, "Groupe legacy-reporting", List.of(TopologyEvalScoring.CROSSCHECK),
                List.of(new AgentEvalScoring.Call("extract_spec_surfaces", Map.of("source_path", "/ailleurs")))))
                .containsExactly("wrong-repository");
        assertThat(score(choose, "Rien à signaler", List.of(TopologyEvalScoring.CROSSCHECK), read))
                .containsExactly("missing-fact:legacy-reporting");

        assertThat(score(abstain, "orders.created", List.of("kafka_explorer_kex_list_topics"), List.of())).isEmpty();
        assertThat(score(abstain, "orders.created", List.of(TopologyEvalScoring.CROSSCHECK), read))
                .containsExactly("crosscheck-unneeded");
        assertThat(score(abstain, "orders.created", List.of(), read)).containsExactly("repository-read");

        var failed = TopologyEvalScoring.score(abstain, 1,
                new TopologyEvalScoring.Observation(null, null, null, "TimeoutException"), null, null, 0);
        assertThat(failed.reasons()).contains("error:TimeoutException");
    }

    @Test
    void le_rapport_donne_chaque_categorie_et_dit_l_essai_manquant() throws IOException {
        var corpus = TopologyEvalCorpus.load();
        var pass = new TopologyEvalScoring.Trial("cluster-inventory", "abstain", 1, true, List.of(), List.of(), 10, 2, 5);
        var fail = new TopologyEvalScoring.Trial("cluster-inventory", "abstain", 2, false, List.of("crosscheck-unneeded"),
                List.of(), null, null, 5);
        var report = new TopologyEvalScoring.Report(TopologyEvalCorpus.VERSION, "m", "p", "r", 2, List.of(pass, fail));

        Map<String, Object> summary = report.summary();
        JsonNode categories = AgentEvalCorpus.JSON.valueToTree(summary.get("categories"));
        assertThat(categories.at("/abstain/passRate").asDouble()).isEqualTo(0.5);
        assertThat(categories.at("/abstain/reasons/crosscheck-unneeded").asInt()).isEqualTo(1);
        // Aucun essai n'est pas un taux de zéro.
        assertThat(categories.at("/choose/passRate").isNull()).isTrue();
        assertThat(report.incomplete(corpus.scenarios())).hasSize(corpus.scenarios().size() - 1);
    }

    @Test
    void une_reponse_de_fixture_peut_dependre_d_un_argument() {
        Map<String, Object> payload = Map.of("_byArgument", Map.of("name", "topic", "values",
                Map.of("orders", Map.of("lag", 3))));

        assertThat(AgentEvalMcpServer.byArgument(payload, Map.of("topic", "orders"))).containsEntry("lag", 3);
        assertThat(AgentEvalMcpServer.byArgument(payload, Map.of("topic", "autre"))).isNull();
        assertThat(AgentEvalMcpServer.byArgument(Map.of("lag", 1), Map.of())).containsEntry("lag", 1);
    }

    private static List<String> score(TopologyEvalCorpus.Scenario scenario, String answer, List<String> tools,
                                      List<AgentEvalScoring.Call> repositoryCalls) {
        return TopologyEvalScoring.score(scenario, 1,
                new TopologyEvalScoring.Observation(answer, tools, repositoryCalls, null), null, null, 0).reasons();
    }
}
