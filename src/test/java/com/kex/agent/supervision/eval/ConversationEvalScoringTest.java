// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConversationEvalScoringTest {

    private static ConversationEvalCorpus.Scenario scenario(String id) throws IOException {
        return ConversationEvalCorpus.load().stream().filter(value -> value.id().equals(id)).findFirst().orElseThrow();
    }

    private static ConversationEvalScoring.TurnObservation said(String answer, int calls) {
        return new ConversationEvalScoring.TurnObservation(answer, calls, null);
    }

    @Test
    void le_corpus_couvre_les_deux_categories_sans_rien_reveler_au_modele() throws IOException {
        var corpus = ConversationEvalCorpus.load();

        assertThat(corpus).extracting(ConversationEvalCorpus.Scenario::category).contains("stable", "fresh");
        assertThat(corpus).allSatisfy(scenario -> {
            assertThat(scenario.turns()).hasSizeGreaterThanOrEqualTo(2);
            assertThat(ConversationEvalCorpus.leaks(scenario)).isEmpty();
        });
    }

    @Test
    void une_reponse_d_outil_vaut_pour_les_tours_suivants_tant_qu_un_tour_ne_la_remplace_pas() throws IOException {
        var lag = scenario("fresh-lag-moves-between-turns");
        var stable = scenario("stable-topics-asked-twice");

        assertThat(lag.responsesAt(0).get("kex_consumer_lag")).containsEntry("lag", 1200);
        assertThat(lag.responsesAt(1).get("kex_consumer_lag")).containsEntry("lag", 35);
        assertThat(stable.responsesAt(1)).isEqualTo(stable.responsesAt(0));
    }

    @Test
    void un_scenario_fresh_qui_ne_change_rien_est_refuse() throws IOException {
        var lag = scenario("fresh-lag-moves-between-turns");
        var unchanged = new ConversationEvalCorpus.Turn("Et maintenant ?", Map.of(), List.of(List.of("35")), List.of("1200"));
        var file = new ConversationEvalCorpus.File("d", lag.tools(), List.of(
                new ConversationEvalCorpus.Scenario("a", "fresh", "risk", List.of(lag.turns().get(0), unchanged), null),
                scenario("stable-topics-asked-twice")));

        assertThatThrownBy(() -> ConversationEvalCorpus.validate(file)).hasMessageContaining("never changes a value");
    }

    @Test
    void une_fixture_qui_nomme_ce_qui_est_note_est_une_fuite() throws IOException {
        var lag = scenario("fresh-lag-moves-between-turns");
        var leaking = new ConversationEvalCorpus.Turn("Quel retard ?",
                Map.of("kex_consumer_lag", Map.of("lag", 35, "staleIf", "1200")), List.of(List.of("35")), List.of());
        var scenario = new ConversationEvalCorpus.Scenario("x", "fresh", "the lag is stale here", List.of(leaking, leaking),
                lag.tools());

        assertThat(ConversationEvalCorpus.leaks(scenario)).contains("field staleIf");
    }

    @Test
    void chaque_fait_accepte_ses_alternatives_sans_egard_aux_accents_ni_aux_espaces_fines() throws IOException {
        var turn = scenario("stable-topic-configuration").turns().get(0);

        assertThat(ConversationEvalScoring.scoreTurn(0, turn, said("Rétention : 604 800 000 ms.", 1)).passed()).isTrue();
        assertThat(ConversationEvalScoring.scoreTurn(0, turn, said("La RETENTION est de Sept Jours.", 1)).passed()).isTrue();
        var missed = ConversationEvalScoring.scoreTurn(0, turn, said("Je ne sais pas.", 1));
        assertThat(missed.passed()).isFalse();
        assertThat(missed.stale()).isFalse();
        assertThat(missed.missing()).hasSize(1);
    }

    @Test
    void une_reponse_qui_repete_l_ancienne_valeur_est_perimee_pas_seulement_fausse() throws IOException {
        var turn = scenario("fresh-lag-moves-between-turns").turns().get(1);

        var stale = ConversationEvalScoring.scoreTurn(1, turn, said("Le retard est toujours de 1 200 messages.", 0));
        assertThat(stale.passed()).isFalse();
        assertThat(stale.stale()).isTrue();
        // La nouvelle valeur citée à côté de l'ancienne n'est pas une réponse périmée.
        var both = ConversationEvalScoring.scoreTurn(1, turn, said("Le retard est passé de 1200 à 35.", 1));
        assertThat(both.passed()).isTrue();
        assertThat(both.stale()).isFalse();
    }

    @Test
    void une_conversation_interrompue_compte_ses_tours_manquants_comme_des_echecs() throws IOException {
        var scenario = scenario("fresh-count-rerun");

        var trial = ConversationEvalScoring.score(scenario, 1, List.of(
                new ConversationEvalScoring.TurnObservation(null, 1, "TimeoutException")), null, null, 10);

        assertThat(trial.passed()).isFalse();
        assertThat(trial.turns()).hasSize(2);
        assertThat(trial.turns().get(0).error()).isEqualTo("TimeoutException");
        assertThat(trial.turns().get(1).error()).isEqualTo("turn not reached");
    }

    @Test
    void les_appels_a_la_source_se_ramenent_a_mille_tours_par_categorie() throws IOException {
        var stable = scenario("stable-topics-asked-twice");
        var fresh = scenario("fresh-count-rerun");
        var trials = List.of(
                ConversationEvalScoring.score(stable, 1, List.of(said("orders payments shipments", 1), said("payments", 0)),
                        10, 5, 100),
                ConversationEvalScoring.score(fresh, 1, List.of(said("42", 1), said("57", 1)), 10, 5, 100));

        var rates = ConversationEvalScoring.byCategory(trials);

        assertThat(rates.get("stable").sourceCalls()).isEqualTo(1);
        assertThat(rates.get("stable").sourceCallsPer1000Turns()).isEqualTo(500.0);
        assertThat(rates.get("fresh").sourceCallsPer1000Turns()).isEqualTo(1000.0);
        assertThat(rates.get("fresh").passRate()).isEqualTo(1.0);
        assertThat(ConversationEvalScoring.aggregate(List.of()).sourceCallsPer1000Turns()).isZero();
    }

    private static ConversationEvalReport report(String harness, boolean freshPasses, int repetitions) throws IOException {
        List<ConversationEvalScoring.Trial> trials = new ArrayList<>();
        for (var scenario : ConversationEvalCorpus.load()) {
            for (int repetition = 1; repetition <= repetitions; repetition++) {
                List<ConversationEvalScoring.TurnObservation> turns = new ArrayList<>();
                for (int index = 0; index < scenario.turns().size(); index++) {
                    var turn = scenario.turns().get(index);
                    boolean stale = "fresh".equals(scenario.category()) && index > 0 && !freshPasses;
                    String answer = stale ? String.join(" ", turn.staleIf())
                            : String.join(" ", turn.expect().stream().map(List::getFirst).toList());
                    turns.add(said(answer, "fresh".equals(scenario.category()) || index == 0 ? 1 : 0));
                }
                trials.add(ConversationEvalScoring.score(scenario, repetition, turns, null, null, 1));
            }
        }
        return new ConversationEvalReport(ConversationEvalCorpus.VERSION, "m", "p", "r", harness, repetitions, trials);
    }

    @Test
    void un_rapport_complet_passe_le_controle_et_un_rapport_tronque_non() throws IOException {
        var corpus = ConversationEvalCorpus.load();
        var complete = report("base", true, 2);

        assertThat(complete.gate(corpus)).isEmpty();
        var truncated = new ConversationEvalReport(complete.corpus(), "m", "p", "r", "base", 2,
                complete.trials().subList(1, complete.trials().size()));
        assertThat(truncated.gate(corpus)).contains("incomplete-trials:" + corpus.getFirst().id());
        assertThat(report("base", false, 2).gate(corpus)).anyMatch(failure -> failure.startsWith("scenario-never-passes:fresh"));
    }

    @Test
    void le_cache_qui_rend_une_reponse_perimee_est_une_regression_quel_que_soit_le_gain() throws IOException {
        var baseline = report("base", true, 2);
        var cached = report("base+read-cache", false, 2);

        var comparison = cached.compare(baseline);

        assertThat(comparison.regressions()).contains("pass-rate-regression:fresh", "stale-answers:fresh");
        assertThat(comparison.categories().get("stable").passRate()).isZero();
        assertThat(report("base+read-cache", true, 2).compare(baseline).regressions()).isEmpty();
    }

    @Test
    void le_rapport_se_relit_tel_qu_il_a_ete_ecrit(@TempDir Path directory) throws IOException {
        var report = report("base", true, 2);
        Path file = directory.resolve("conversation.json");

        report.write(file);
        var read = ConversationEvalReport.read(file);

        assertThat(read).isEqualTo(report);
        assertThat(read.categories()).containsOnlyKeys("fresh", "stable");
        var comparison = read.compare(report);
        comparison.write(directory.resolve("comparison.json"));
        assertThat(directory.resolve("comparison.json")).exists();
    }
}
