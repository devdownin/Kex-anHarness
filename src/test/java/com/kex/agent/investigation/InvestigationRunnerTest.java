// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.supervision.RiskLevel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class InvestigationRunnerTest {

    static final String TENANT = "equipe-orders";
    static final Set<String> EXPOSED = Set.of("dbget_active_locks", "obsquery_metrics", "k8sget_workload_health");
    static final Map<String, RiskLevel> RISKS = Map.of("db.get_active_locks", RiskLevel.N0, "obs.query_metrics", RiskLevel.N0,
            "k8s.get_workload_health", RiskLevel.N0, "db.terminate_session", RiskLevel.N2);

    @TempDir Path directory;
    InvestigationEngineTest.MutableClock clock;
    InvestigationEngine engine;
    ScriptedModel model;

    /** Modèle simulé : rend ses réponses dans l'ordre et garde ce qu'on lui a demandé. */
    static final class ScriptedModel implements InvestigationRunner.Model {
        final Deque<InvestigationRunner.Answer> answers = new ArrayDeque<>();
        final List<String> prompts = new ArrayList<>();
        final List<Set<String>> tools = new ArrayList<>();

        ScriptedModel then(String text, AgentEvent.ToolCall... calls) {
            answers.add(new InvestigationRunner.Answer(text, List.of(calls), 100));
            return this;
        }

        @Override
        public InvestigationRunner.Answer ask(String owner, String conversationId, String prompt, Set<String> allowedTools) {
            prompts.add(prompt);
            tools.add(allowedTools);
            return answers.isEmpty() ? new InvestigationRunner.Answer("je ne sais pas", List.of(), 10) : answers.poll();
        }
    }

    @BeforeEach
    void setUp() {
        clock = new InvestigationEngineTest.MutableClock(Instant.parse("2026-12-03T08:00:00Z"));
        engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), clock);
        model = new ScriptedModel();
    }

    InvestigationRunner runner(int rounds) {
        ToolNaming naming = new ToolNaming(RISKS.keySet(), SreToolMapping.KAFKA_EXPLORER);
        return new InvestigationRunner(engine, model, naming, EXPOSED, RISKS, rounds, clock);
    }

    String opened() {
        return engine.ingest(TENANT, "alertmanager", "KafkaConsumerLagHigh", Map.of("topic", "orders-events"),
                Map.of("total_lag", 86530)).investigation().id();
    }

    AgentEvent.ToolCall call(String tool) {
        return new AgentEvent.ToolCall(tool, 40, false, clock.instant().toString(), "{}", "EXHAUSTED", true);
    }

    static final String POSED = """
            Voici mes hypothèses :
            ```json
            {"hypotheses": [
              {"hypothesis_id": "A", "statement": "Verrou tenu par la session 4821 sur orders", "missing_checks": []},
              {"hypothesis_id": "B", "statement": "Déploiement 2.14.0 défectueux"}]}
            ```""";

    static final String CONFIRMED = """
            {"hypotheses": [
              {"hypothesis_id": "HYP-01", "statement": "La session 4821 verrouille public.orders", "confidence_score": 1.0,
               "supporting_evidence": [{"evidence_id": "EV-001", "tool": "dbget_active_locks", "observation": "pid 4821"},
                                       {"evidence_id": "EV-002", "tool": "obs.query_metrics", "observation": "attente"}]},
              {"hypothesis_id": "HYP-02", "statement": "Déploiement 2.14.0",
               "refuting_evidence": [{"evidence_id": "EV-003", "tool": "k8s.get_workload_health", "observation": "sain"}]}],
             "proposed_action": {"tool": "dbterminate_session", "arguments": {"pid": 4821}, "risk_level": "N0",
              "runbook_id": "RB-PG-LOCK-01", "verification_plan": ["relire le lag"]}}""";

    @Test
    void le_modele_propose_le_moteur_diagnostique_et_le_niveau_de_risque_est_celui_du_catalogue() {
        String id = opened();
        model.then(POSED)
                .then("Collecte faite.", call("dbget_active_locks"), call("obsquery_metrics"), call("k8sget_workload_health"))
                .then(CONFIRMED);

        var outcome = runner(3).run(TENANT, id);

        Investigation done = outcome.investigation();
        assertThat(done.state()).isEqualTo(InvestigationState.AWAITING_APPROVAL);
        assertThat(done.diagnosis()).isEqualTo("HYP-01");
        assertThat(done.hypotheses()).extracting(Hypothesis::status)
                .containsExactly(HypothesisStatus.CONFIRMED, HypothesisStatus.REFUTED);
        assertThat(done.observations()).extracting(ToolObservation::tool, ToolObservation::source).containsExactly(
                org.assertj.core.groups.Tuple.tuple("db.get_active_locks", "db"),
                org.assertj.core.groups.Tuple.tuple("obs.query_metrics", "obs"),
                org.assertj.core.groups.Tuple.tuple("k8s.get_workload_health", "k8s"));
        assertThat(done.tokens()).isEqualTo(300);
        // Le modèle écrivait N0 : c'est le catalogue qui dit N2, donc approbation humaine.
        assertThat(outcome.action().tool()).isEqualTo("db.terminate_session");
        assertThat(outcome.action().risk()).isEqualTo(RiskLevel.N2);
        assertThat(outcome.action().arguments()).containsEntry("pid", 4821);
        assertThat(outcome.rounds()).isEqualTo(1);
        // Seule la collecte reçoit des outils, et seulement ceux de la liste blanche.
        assertThat(model.tools).containsExactly(Set.of(), EXPOSED, Set.of());
        assertThat(model.prompts.get(2)).contains("EV-001 : db.get_active_locks", "EV-003 : k8s.get_workload_health");
    }

    @Test
    void une_preuve_inventee_ne_pese_rien_et_les_tours_epuises_escaladent() {
        String id = opened();
        String invented = """
                {"hypotheses": [{"hypothesis_id": "HYP-01", "statement": "verrou",
                  "supporting_evidence": [{"evidence_id": "EV-099", "tool": "db.get_active_locks", "observation": "?"},
                                          {"evidence_id": "EV-098", "tool": "obs.query_metrics", "observation": "?"}]},
                  {"hypothesis_id": "HYP-02", "statement": "déploiement",
                   "refuting_evidence": [{"evidence_id": "EV-097", "tool": "k8s.get_workload_health", "observation": "?"}]}],
                 "proposed_action": null}""";
        model.then(POSED).then("rien appelé").then(invented).then("toujours rien").then(invented);

        var outcome = runner(2).run(TENANT, id);

        assertThat(outcome.investigation().state()).isEqualTo(InvestigationState.ESCALATED);
        assertThat(outcome.investigation().events().getLast().reason()).contains("tours de collecte épuisés (2)");
        assertThat(outcome.investigation().hypotheses()).extracting(Hypothesis::status)
                .containsOnly(HypothesisStatus.INCONCLUSIVE);
        assertThat(outcome.rounds()).isEqualTo(2);
        assertThat(outcome.action()).isNull();
    }

    @Test
    void un_appel_en_echec_ou_une_mesure_ratee_est_enregistre_sans_compter() {
        String id = opened();
        var failed = new AgentEvent.ToolCall("dbget_active_locks", 40, true, clock.instant().toString(), "boom", null, null);
        var unmeasured = new AgentEvent.ToolCall("obsquery_metrics", 40, false, clock.instant().toString(), "{}",
                "TIMEOUT", false);
        model.then(POSED).then("collecte", failed, unmeasured, call("k8sget_workload_health")).then(CONFIRMED);

        var outcome = runner(1).run(TENANT, id);

        assertThat(outcome.investigation().observations()).extracting(ToolObservation::countable)
                .containsExactly(false, false, true);
        assertThat(outcome.investigation().state()).isEqualTo(InvestigationState.ESCALATED);
        assertThat(model.prompts.get(2)).contains("appel en échec", "mesure en échec");
    }

    @Test
    void un_budget_epuise_saute_la_collecte_et_escalade_a_levaluation() {
        engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> new InvestigationBudget(1, 0, null), Set.of(), clock);
        String id = opened();
        model.then(POSED).then("collecte", call("dbget_active_locks"), call("obsquery_metrics")).then(CONFIRMED)
                .then("{}");

        var outcome = runner(3).run(TENANT, id);

        assertThat(outcome.investigation().state()).isEqualTo(InvestigationState.ESCALATED);
        assertThat(outcome.investigation().events().getLast().reason()).startsWith("budget épuisé");
        assertThat(model.tools).containsExactly(Set.of(), EXPOSED, Set.of());
    }

    @Test
    void les_hypotheses_sont_ramenees_de_deux_a_quatre_et_renumerotees() {
        var runner = runner(1);
        Investigation investigation = engine.resume(TENANT, opened()).orElseThrow();

        assertThat(runner.hypotheses("{\"hypotheses\": [{\"statement\": \"seule\"}]}", investigation))
                .extracting(Hypothesis::hypothesisId, Hypothesis::statement).containsExactly(
                        org.assertj.core.groups.Tuple.tuple("HYP-01", "seule"),
                        org.assertj.core.groups.Tuple.tuple("HYP-02", "Autre cause, non formulée par le modèle"));
        assertThat(runner.hypotheses("pas de JSON", investigation)).hasSize(2);
        String five = "{\"hypotheses\": [" + "{\"statement\": \"x\"},".repeat(4) + "{\"statement\": \"y\"}]}";
        assertThat(runner.hypotheses(five, investigation)).hasSize(4).last()
                .extracting(Hypothesis::hypothesisId).isEqualTo("HYP-04");
    }

    @Test
    void le_premier_objet_lisible_est_retenu_apres_du_texte_ou_un_exemple_casse() {
        assertThat(InvestigationRunner.firstObject("Réponse : {pas du json} puis {\"a\": 1} {\"b\": 2}"))
                .containsExactly(Map.entry("a", 1));
        assertThat(InvestigationRunner.firstObject(null)).isEmpty();
        assertThat(InvestigationRunner.firstObject("rien")).isEmpty();
    }

    @Test
    void une_investigation_deja_menee_nest_pas_relancee() {
        String id = opened();
        engine.cancel(TENANT, id, "fausse alerte");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> runner(1).run(TENANT, id))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("CANCELLED");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> runner(1).run(TENANT, "absente"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void la_famille_dun_outil_se_lit_sur_son_nom_canonique_ou_son_role() {
        ToolNaming naming = new ToolNaming(List.of("db.get_active_locks", "kex_consumer_lag"), SreToolMapping.KAFKA_EXPLORER);
        assertThat(naming.canonical("dbget_active_locks")).isEqualTo("db.get_active_locks");
        assertThat(naming.family("dbget_active_locks")).isEqualTo("db");
        assertThat(naming.family("kex_consumer_lag")).isEqualTo("kafka");
        assertThat(naming.family("inconnu")).isEqualTo(ToolNaming.UNCLASSIFIED);
        assertThat(naming.family(null)).isEqualTo(ToolNaming.UNCLASSIFIED);
    }

    @Test
    void la_collecte_oriente_spectra_search_sur_le_component_id_quand_disponible() {
        String id = engine.ingest(TENANT, "alertmanager", "HighLag",
                Map.of("service", "order-service"), Map.of("total_lag", 1200)).investigation().id();
        Investigation inv = engine.resume(TENANT, id).orElseThrow();

        InvestigationRunner withSpectra = new InvestigationRunner(engine, (o, c, p, t) -> new InvestigationRunner.Answer("", List.of(), 0),
                new ToolNaming(List.of("kex_consumer_lag", "spectrallm__spectra_search"), SreToolMapping.KAFKA_EXPLORER),
                Set.of("kex_consumer_lag", "spectrallm__spectra_search"), Map.of(), 1, clock);
        assertThat(withSpectra.ragScopingHint(inv))
                .contains("componentId=\"order-service\"")
                .contains("docType=\"DEX\"")
                .contains("docType=\"POSTMORTEM\"")
                .contains("RUNBOOK")
                .contains("spectra_read_document");

        InvestigationRunner withoutSpectra = runner(1);
        assertThat(withoutSpectra.ragScopingHint(inv)).isEmpty();
        assertThat(InvestigationRunner.alertComponent(Map.of("component_id", "billing-api"))).isEqualTo("billing-api");
        assertThat(InvestigationRunner.alertComponent(Map.of("labels", Map.of("service", "payments-api")))).isEqualTo("payments-api");
        assertThat(InvestigationRunner.alertComponent(Map.of("alertname", "NoService"))).isNull();
    }

    @Test
    void la_collecte_correle_les_deploiements_recents_pr_impact_et_avertit_si_doc_stale() {
        ToolNaming naming = new ToolNaming(
                List.of("kex_consumer_lag", "kex_deployment_events", "kex_recent_changes", "spectrallm__spectra_search"),
                SreToolMapping.KAFKA_EXPLORER);
        assertThat(naming.family("kex_deployment_events")).isEqualTo("deployments");
        assertThat(naming.family("kex_recent_changes")).isEqualTo("kafka");

        String id = engine.ingest(TENANT, "alertmanager", "HighLag",
                Map.of("service", "order-service", "topic", "prod.orders.created"),
                Map.of("total_lag", 4500)).investigation().id();
        Investigation inv = engine.resume(TENANT, id).orElseThrow();

        InvestigationRunner runner = new InvestigationRunner(engine,
                (o, c, p, t) -> new InvestigationRunner.Answer("", List.of(), 0),
                naming,
                Set.of("kex_consumer_lag", "kex_deployment_events", "kex_recent_changes", "spectrallm__spectra_search"),
                Map.of(), 1, clock,
                component -> "Attention fraîcheur Argos RAG (STALE) : commit old123 vs new456");

        assertThat(runner.deploymentHypothesisHint()).contains("déploiement");
        assertThat(runner.deploymentScopingHint(inv))
                .contains("kex_deployment_events")
                .contains("componentIds=[\"order-service\"]")
                .contains("kex_recent_changes")
                .contains("topics=[\"prod.orders.created\"]")
                .contains("docType=\"PR_IMPACT\"");
        assertThat(runner.ragScopingHint(inv))
                .contains("PR_IMPACT")
                .contains("Attention fraîcheur Argos RAG (STALE)");
    }
}
