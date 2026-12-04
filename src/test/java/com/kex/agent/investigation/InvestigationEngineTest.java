// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.RiskLevel;
import com.kex.agent.supervision.StopReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvestigationEngineTest {

    static final String TENANT = "equipe-orders";
    static final Map<String, Object> ALERT = Map.of("alert_name", "KafkaConsumerLagHigh", "topic", "orders-events");

    @TempDir Path directory;
    MutableClock clock;
    InvestigationBudget budget;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-03T08:00:00Z"));
        budget = InvestigationBudget.DEFAULT;
    }

    InvestigationEngine engine() {
        return new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> budget, Set.of("memory.get_validated_runbook"), clock);
    }

    static Hypothesis open(String id, List<Evidence> support, List<Evidence> refuting) {
        return new Hypothesis(id, "énoncé " + id, HypothesisStatus.PROPOSED, null, null, support, refuting, List.of(),
                List.of());
    }

    static Evidence cite(String id, String tool) {
        return new Evidence(id, null, tool, null, "observé");
    }

    ToolEnvelope success(String source) {
        return new ToolEnvelope(ToolEnvelope.Status.SUCCESS, new ToolEnvelope.Provenance(source, clock.instant(), 40L,
                RiskLevel.N0, false, List.of()), new ToolEnvelope.Coverage(StopReason.EXHAUSTED), Map.of(), false);
    }

    String started(InvestigationEngine engine) {
        String id = engine.ingest(TENANT, "alertmanager", "KafkaConsumerLagHigh", Map.of("topic", "orders-events"), ALERT)
                .investigation().id();
        engine.triage(TENANT, id);
        engine.hypothesize(TENANT, id, List.of(open("HYP-DB", List.of(), List.of()), open("HYP-DEPLOY", List.of(), List.of())));
        return id;
    }

    @Test
    void le_scenario_etalon_va_de_lalerte_au_diagnostic_puis_a_la_confirmation() {
        InvestigationEngine engine = engine();
        String id = started(engine);
        assertThat(engine.resume(TENANT, id).orElseThrow().state()).isEqualTo(InvestigationState.INVESTIGATING);

        ToolObservation locks = engine.record(TENANT, id, "db.get_active_locks", success("pg-orders-prod"), true, 300);
        ToolObservation metrics = engine.record(TENANT, id, "obs.query_metrics", success("prometheus"), true, 200);
        ToolObservation pods = engine.record(TENANT, id, "k8s.get_workload_health", success("kubernetes"), true, 100);
        assertThat(List.of(locks.evidenceId(), metrics.evidenceId(), pods.evidenceId()))
                .containsExactly("EV-001", "EV-002", "EV-003");

        var evaluation = engine.evaluate(TENANT, id, List.of(
                open("HYP-DB", List.of(cite("EV-001", "db.get_active_locks"), cite("EV-002", "obs.query_metrics")), List.of()),
                open("HYP-DEPLOY", List.of(), List.of(cite("EV-003", "k8s.get_workload_health")))));

        Investigation diagnosed = evaluation.investigation();
        assertThat(diagnosed.state()).isEqualTo(InvestigationState.DIAGNOSED);
        assertThat(diagnosed.diagnosis()).isEqualTo("HYP-DB");
        assertThat(diagnosed.toolCalls()).isEqualTo(3);
        assertThat(diagnosed.tokens()).isEqualTo(600);
        assertThat(diagnosed.events()).extracting(InvestigationEvent::to).containsExactly(InvestigationState.INGESTED,
                InvestigationState.TRIAGED, InvestigationState.HYPOTHESIZING, InvestigationState.INVESTIGATING,
                InvestigationState.EVALUATING, InvestigationState.DIAGNOSED);

        assertThat(engine.conclude(TENANT, id, null, false).state()).isEqualTo(InvestigationState.CONFIRMING);
    }

    @Test
    void une_action_n2_attend_un_humain_et_une_n0_autorisee_sexecute() {
        for (var expected : Map.of(RiskLevel.N2, InvestigationState.AWAITING_APPROVAL, RiskLevel.N0,
                InvestigationState.REMEDIATING).entrySet()) {
            InvestigationEngine engine = engine();
            String id = engine.ingest(TENANT, "src-" + expected.getKey(), "a", Map.of(), Map.of()).investigation().id();
            engine.triage(TENANT, id);
            engine.hypothesize(TENANT, id, List.of(open("A", List.of(), List.of()), open("B", List.of(), List.of())));
            engine.record(TENANT, id, "db.get_active_locks", success("pg"), true, 0);
            engine.record(TENANT, id, "obs.query_metrics", success("prom"), true, 0);
            engine.record(TENANT, id, "k8s.get_workload_health", success("k8s"), true, 0);
            engine.evaluate(TENANT, id, List.of(open("A", List.of(cite("EV-001", "db.get_active_locks"),
                    cite("EV-002", "obs.query_metrics")), List.of()), open("B", List.of(), List.of(cite("EV-003", "k8s.get_workload_health")))));
            assertThat(engine.conclude(TENANT, id, expected.getKey(), true).state()).isEqualTo(expected.getValue());
        }
    }

    @Test
    void une_alerte_deja_couverte_rejoint_linvestigation_ouverte_du_meme_locataire() {
        InvestigationEngine engine = engine();
        var first = engine.ingest(TENANT, "alertmanager", "Lag", Map.of("topic", "t", "env", "prod"), ALERT);
        var again = engine.ingest(TENANT, "alertmanager", "Lag", Map.of("env", "prod", "topic", "t"), ALERT);
        var other = engine.ingest("autre-equipe", "alertmanager", "Lag", Map.of("topic", "t", "env", "prod"), ALERT);

        assertThat(first.duplicate()).isFalse();
        assertThat(again.duplicate()).isTrue();
        assertThat(again.investigation().id()).isEqualTo(first.investigation().id());
        assertThat(other.duplicate()).isFalse();
        assertThat(InvestigationEngine.dedupKey(TENANT, "s", "a", null)).isEqualTo(TENANT + "|s|a|");

        engine.cancel(TENANT, first.investigation().id(), "alerte résolue");
        assertThat(engine.ingest(TENANT, "alertmanager", "Lag", Map.of("topic", "t", "env", "prod"), ALERT).duplicate()).isFalse();
    }

    @Test
    void une_investigation_reprend_apres_redemarrage_a_son_dernier_checkpoint() {
        String id = started(engine());
        engine().record(TENANT, id, "db.get_active_locks", success("pg"), true, 50);

        InvestigationEngine restarted = engine();
        Investigation resumed = restarted.resume(TENANT, id).orElseThrow();
        assertThat(resumed.state()).isEqualTo(InvestigationState.INVESTIGATING);
        assertThat(resumed.observations()).extracting(ToolObservation::evidenceId).containsExactly("EV-001");
        assertThat(resumed.hypotheses()).extracting(Hypothesis::hypothesisId).containsExactly("HYP-DB", "HYP-DEPLOY");
        assertThat(resumed.alert()).containsAllEntriesOf(ALERT).containsEntry("source", "alertmanager");
        assertThat(restarted.record(TENANT, id, "obs.query_metrics", success("prom"), true, 0).evidenceId()).isEqualTo("EV-002");
        assertThat(restarted.list(TENANT)).extracting(Investigation::id).containsExactly(id);
    }

    @Test
    void un_autre_locataire_ne_voit_ni_ne_touche_linvestigation() {
        InvestigationEngine engine = engine();
        String id = started(engine);

        assertThat(engine.resume("intrus", id)).isEmpty();
        assertThat(engine.list("intrus")).isEmpty();
        assertThatThrownBy(() -> engine.record("intrus", id, "x", success("s"), true, 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("introuvable");
    }

    @Test
    void le_budget_dappels_epuise_empeche_lappel_suivant_et_fait_escalader_avec_la_fiche() {
        budget = new InvestigationBudget(2, 0, Duration.ZERO);
        InvestigationEngine engine = engine();
        String id = started(engine);
        engine.ensureBudget(TENANT, id);
        engine.record(TENANT, id, "db.get_active_locks", success("pg"), true, 0);
        engine.record(TENANT, id, "obs.query_metrics", success("prom"), true, 0);

        assertThatThrownBy(() -> engine.ensureBudget(TENANT, id))
                .isInstanceOf(InvestigationEngine.BudgetExhaustedException.class).hasMessageContaining("appels d'outils (2/2)");

        var evaluation = engine.evaluate(TENANT, id, List.of(
                open("HYP-DB", List.of(cite("EV-001", "db.get_active_locks")), List.of()),
                open("HYP-DEPLOY", List.of(), List.of())));
        assertThat(evaluation.investigation().state()).isEqualTo(InvestigationState.ESCALATED);
        assertThat(evaluation.investigation().hypotheses()).extracting(Hypothesis::status)
                .containsOnly(HypothesisStatus.INCONCLUSIVE);
        assertThat(evaluation.investigation().hypotheses().get(0).supportingEvidence()).hasSize(1);
        assertThat(evaluation.investigation().events().getLast().reason()).contains("budget épuisé");
    }

    @Test
    void le_budget_de_duree_part_du_triage_et_le_budget_de_jetons_compte_le_raisonnement() {
        budget = new InvestigationBudget(0, 1_000, Duration.ofMinutes(10));
        InvestigationEngine engine = engine();
        String id = started(engine);

        clock.advance(Duration.ofMinutes(10));
        assertThatThrownBy(() -> engine.ensureBudget(TENANT, id)).hasMessageContaining("durée (600 s/600 s)");

        budget = new InvestigationBudget(0, 1_000, Duration.ZERO);
        InvestigationEngine tokens = engine();
        String other = tokens.ingest(TENANT, "s", "jetons", Map.of(), Map.of()).investigation().id();
        tokens.triage(TENANT, other);
        tokens.recordTokens(TENANT, other, 1_000);
        assertThatThrownBy(() -> tokens.ensureBudget(TENANT, other)).hasMessageContaining("jetons (1000/1000)");
    }

    @Test
    void des_preuves_insuffisantes_avec_du_budget_renvoient_a_la_collecte() {
        InvestigationEngine engine = engine();
        String id = started(engine);
        engine.record(TENANT, id, "memory.get_validated_runbook", success("kex-memory"), true, 0);

        var evaluation = engine.evaluate(TENANT, id, null);

        assertThat(evaluation.investigation().state()).isEqualTo(InvestigationState.INVESTIGATING);
        assertThat(evaluation.investigation().observations().getFirst().documentary()).isTrue();
        assertThat(evaluation.assessments()).allMatch(a -> !a.blockers().isEmpty());
    }

    @Test
    void un_blocage_declare_escalade_depuis_la_collecte() {
        InvestigationEngine engine = engine();
        String id = started(engine);

        Investigation escalated = engine.escalate(TENANT, id, "outil de base de données indisponible");

        assertThat(escalated.state()).isEqualTo(InvestigationState.ESCALATED);
        assertThat(escalated.events().getLast().reason()).isEqualTo("outil de base de données indisponible");
        assertThat(escalated.hypotheses()).extracting(Hypothesis::status).containsOnly(HypothesisStatus.INCONCLUSIVE);
    }

    @Test
    void les_gestes_hors_de_la_machine_a_etats_sont_refuses() {
        InvestigationEngine engine = engine();
        String id = engine.ingest(TENANT, "s", "a", Map.of(), Map.of()).investigation().id();

        assertThatThrownBy(() -> engine.record(TENANT, id, "x", success("s"), true, 0))
                .hasMessageContaining("Aucune collecte en cours");
        assertThatThrownBy(() -> engine.evaluate(TENANT, id, null)).isInstanceOf(IllegalArgumentException.class);
        engine.triage(TENANT, id);
        assertThatThrownBy(() -> engine.cancel(TENANT, id, "trop tard")).hasMessageContaining("Transition refusée");
        assertThatThrownBy(() -> engine.hypothesize(TENANT, id, List.of(open("A", List.of(), List.of()))))
                .hasMessageContaining("de 2 à 4");
        assertThatThrownBy(() -> engine.hypothesize(TENANT, id, List.of(open("A", List.of(), List.of()),
                open("A", List.of(), List.of())))).hasMessageContaining("en double");
        assertThatThrownBy(() -> engine.hypothesize(TENANT, id, List.of(open("A", List.of(), List.of()),
                open("B", List.of(), List.of()), open("C", List.of(), List.of()), open("D", List.of(), List.of()),
                open("E", List.of(), List.of())))).hasMessageContaining("de 2 à 4");
        assertThatThrownBy(() -> engine.ingest(" ", "s", "a", Map.of(), Map.of())).hasMessageContaining("locataire");
        assertThatThrownBy(() -> engine.ingest(TENANT, "s", null, Map.of(), Map.of())).hasMessageContaining("nom d'alerte");
    }

    @Test
    void le_modele_ne_peut_pas_imposer_son_score_a_la_pose_des_hypotheses() {
        InvestigationEngine engine = engine();
        String id = engine.ingest(TENANT, "s", "a", Map.of(), Map.of()).investigation().id();
        engine.triage(TENANT, id);

        Investigation posed = engine.hypothesize(TENANT, id, List.of(
                new Hypothesis("A", "sûr", HypothesisStatus.SUPPORTED, 0.99, null, List.of(cite("EV-001", "x")),
                        List.of(), List.of(), List.of()),
                open("B", List.of(), List.of())));

        assertThat(posed.hypotheses()).extracting(Hypothesis::status).containsOnly(HypothesisStatus.PROPOSED);
        assertThat(posed.hypotheses().getFirst().confidenceScore()).isZero();
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
