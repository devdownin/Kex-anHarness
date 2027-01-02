// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.supervision.RiskLevel;
import com.kex.agent.supervision.StopReason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class InformationGainToolAdvisorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2027-01-02T12:00:00Z"), ZoneOffset.UTC);
    private static final Set<String> DOCUMENTARY = Set.of("memory.search_similar_incidents", "memory.get_validated_runbook");

    @Test
    void privilegie_une_deuxieme_famille_probante_et_les_controles_bloquants_plutot_que_le_documentaire(@TempDir Path dir) {
        List<String> catalog = List.of("kafka.get_consumer_lag", "kafka.describe_topic", "db.get_active_locks",
                "logs.search_errors", "memory.search_similar_incidents");
        ToolNaming naming = new ToolNaming(catalog, SreToolMapping.KAFKA_EXPLORER);

        InvestigationEngine engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), dir),
                new HypothesisEngine(0.85), t -> InvestigationBudget.DEFAULT, DOCUMENTARY, CLOCK);
        String id = engine.ingest("t1", "alerte", "ConsumerLagHigh", Map.of("service", "orders"),
                Map.of("service", "orders")).investigation().id();
        engine.triage("t1", id);
        engine.hypothesize("t1", id, List.of(
                new Hypothesis("HYP-01", "Verrouillage base de données bloquant le consommateur",
                        HypothesisStatus.PROPOSED, 0.0, null, List.of(), List.of(), List.of(),
                        List.of("[bloquant] vérifier les verrous db actifs")),
                new Hypothesis("HYP-02", "Erreur applicative dans les logs",
                        HypothesisStatus.PROPOSED, 0.0, null, List.of(), List.of(), List.of(), List.of())));
        ToolEnvelope env = new ToolEnvelope(ToolEnvelope.Status.SUCCESS,
                new ToolEnvelope.Provenance("kafka", CLOCK.instant(), 15L, RiskLevel.N0, false, List.of()),
                new ToolEnvelope.Coverage(StopReason.EXHAUSTED), null, false);
        engine.record("t1", id, "kafka.get_consumer_lag", env, true, 50L);
        Investigation investigation = engine.resume("t1", id).orElseThrow();

        List<InformationGainToolAdvisor.Recommendation> recs = InformationGainToolAdvisor.recommend(
                investigation, Set.copyOf(catalog), naming, DOCUMENTARY, 4);

        assertThat(recs).isNotEmpty();
        // db.get_active_locks : famille non observée (db) + cible le contrôle [bloquant] + coût léger (1.0).
        assertThat(recs.getFirst().canonicalTool()).isEqualTo("db.get_active_locks");
        assertThat(recs.getFirst().reason()).contains("nouvelle famille probante").contains("[bloquant]");
        // kafka.get_consumer_lag est déjà appelé : absent des recommandations.
        assertThat(recs).extracting(InformationGainToolAdvisor.Recommendation::canonicalTool)
                .doesNotContain("kafka.get_consumer_lag");
        // Le documentaire passe derrière les familles probantes non observées.
        assertThat(recs.getLast().canonicalTool()).isEqualTo("memory.search_similar_incidents");
    }

    @Test
    void le_guidage_n_altere_jamais_allowed_tools_et_injecte_les_priorites_dans_le_prompt_de_collecte(@TempDir Path dir) {
        List<String> catalog = List.of("kafka.get_consumer_lag", "db.get_active_locks", "memory.search_similar_incidents");
        ToolNaming naming = new ToolNaming(catalog, SreToolMapping.KAFKA_EXPLORER);
        Set<String> allowed = Set.copyOf(catalog);
        Map<String, RiskLevel> risks = Map.of(
                "kafka.get_consumer_lag", RiskLevel.N0,
                "db.get_active_locks", RiskLevel.N0,
                "memory.search_similar_incidents", RiskLevel.N0);

        InvestigationEngine engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), dir),
                new HypothesisEngine(0.85), t -> InvestigationBudget.DEFAULT, DOCUMENTARY, CLOCK);
        String id = engine.ingest("t1", "alerte", "ConsumerLagHigh", Map.of(),
                Map.of("service", "orders", "topic", "orders.events")).investigation().id();

        List<String> collectionPrompts = new ArrayList<>();
        List<Set<String>> seenAllowed = new ArrayList<>();
        InvestigationRunner.Model model = (owner, conv, prompt, tools) -> {
            if (tools.isEmpty() && prompt.contains("Pose de 2 à 4 hypothèses")) {
                return new InvestigationRunner.Answer("""
                        {"hypotheses":[
                          {"hypothesis_id":"HYP-01","statement":"Verrou DB sur orders","missing_checks":["[bloquant] vérifier db locks"]},
                          {"hypothesis_id":"HYP-02","statement":"Saturation Kafka","missing_checks":[]}
                        ]}""", List.of(), 100);
            }
            if (!tools.isEmpty()) {
                collectionPrompts.add(prompt);
                seenAllowed.add(tools);
                return new InvestigationRunner.Answer("Observations faites.", List.of(
                        new AgentEvent.ToolCall("db.get_active_locks", 20L, false, CLOCK.instant().toString(), "{}", "EXHAUSTED", true),
                        new AgentEvent.ToolCall("kafka.get_consumer_lag", 15L, false, CLOCK.instant().toString(), "{}", "EXHAUSTED", true)),
                        250);
            }
            return new InvestigationRunner.Answer("""
                    {"hypotheses":[
                      {"hypothesis_id":"HYP-01","statement":"Verrou DB sur orders",
                       "supporting_evidence":[
                         {"evidence_id":"EV-001","tool":"db.get_active_locks","observation":"verrou actif"},
                         {"evidence_id":"EV-002","tool":"kafka.get_consumer_lag","observation":"lag bloqué"}],
                       "refuting_evidence":[],"missing_checks":[]},
                      {"hypothesis_id":"HYP-02","statement":"Saturation Kafka",
                       "supporting_evidence":[],
                       "refuting_evidence":[{"evidence_id":"EV-002","tool":"kafka.get_consumer_lag","observation":"broker sain"}],
                       "missing_checks":[]}
                    ],"proposed_action":null}""", List.of(), 120);
        };

        InvestigationRunner guided = new InvestigationRunner(engine, model, naming, allowed, risks, 3, CLOCK,
                c -> "", DOCUMENTARY, true);
        InvestigationRunner.Outcome outcome = guided.run("t1", id);

        assertThat(outcome.investigation().state()).isEqualTo(InvestigationState.CONFIRMING);
        assertThat(outcome.rounds()).isEqualTo(1);
        assertThat(collectionPrompts).singleElement().asString()
                .contains("Priorités de collecte (gain d'information / coût)")
                .contains("db.get_active_locks");
        // La liste d'outils autorisés passée au modèle reste strictement identique (préfixe de cache intact).
        assertThat(seenAllowed).singleElement().isEqualTo(allowed);
    }

    @Test
    void la_contre_verification_conditionnelle_s_active_sur_n2_et_rejette_une_action_non_approuvee(@TempDir Path dir) {
        List<String> catalog = List.of("kafka.get_consumer_lag", "db.get_active_locks");
        ToolNaming naming = new ToolNaming(catalog, SreToolMapping.KAFKA_EXPLORER);
        Map<String, RiskLevel> risks = Map.of(
                "kafka.get_consumer_lag", RiskLevel.N0,
                "db.get_active_locks", RiskLevel.N0,
                "db.terminate_session", RiskLevel.N2);

        InvestigationEngine engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), dir),
                new HypothesisEngine(0.85), t -> InvestigationBudget.DEFAULT, DOCUMENTARY, CLOCK);
        String id = engine.ingest("t1", "alerte", "ConsumerLagHigh", Map.of(),
                Map.of("service", "orders")).investigation().id();

        List<String> verificationPrompts = new ArrayList<>();
        InvestigationRunner.Model model = (owner, conv, prompt, tools) -> {
            if (prompt.contains("Contre-vérification de sûreté")) {
                verificationPrompts.add(prompt);
                return new InvestigationRunner.Answer("{\"approved\":false,\"reason\":\"Session non vérifiée\"}", List.of(), 40);
            }
            if (tools.isEmpty() && prompt.contains("Pose de 2 à 4 hypothèses")) {
                return new InvestigationRunner.Answer("""
                        {"hypotheses":[
                          {"hypothesis_id":"HYP-01","statement":"Verrou DB","missing_checks":[]},
                          {"hypothesis_id":"HYP-02","statement":"Saturation Kafka","missing_checks":[]}
                        ]}""", List.of(), 80);
            }
            if (!tools.isEmpty()) {
                return new InvestigationRunner.Answer("Collecte faite.", List.of(
                        new AgentEvent.ToolCall("db.get_active_locks", 10L, false, CLOCK.instant().toString(), "{}", "EXHAUSTED", true),
                        new AgentEvent.ToolCall("kafka.get_consumer_lag", 10L, false, CLOCK.instant().toString(), "{}", "EXHAUSTED", true)),
                        100);
            }
            return new InvestigationRunner.Answer("""
                    {"hypotheses":[
                      {"hypothesis_id":"HYP-01","statement":"Verrou DB",
                       "supporting_evidence":[
                         {"evidence_id":"EV-001","tool":"db.get_active_locks","observation":"verrou"},
                         {"evidence_id":"EV-002","tool":"kafka.get_consumer_lag","observation":"lag"}],
                       "refuting_evidence":[],"missing_checks":[]},
                      {"hypothesis_id":"HYP-02","statement":"Saturation Kafka",
                       "supporting_evidence":[],
                       "refuting_evidence":[{"evidence_id":"EV-002","tool":"kafka.get_consumer_lag","observation":"sain"}],
                       "missing_checks":[]}
                    ],"proposed_action":{"tool":"db.terminate_session","arguments":{"pid":42},"risk_level":"N2"}}""",
                    List.of(), 90);
        };

        InvestigationRunner runner = new InvestigationRunner(engine, model, naming, Set.copyOf(catalog), risks, 3, CLOCK,
                c -> "", DOCUMENTARY, false, true);
        InvestigationRunner.Outcome outcome = runner.run("t1", id);

        assertThat(verificationPrompts).hasSize(1);
        assertThat(verificationPrompts.getFirst()).contains("db.terminate_session").contains("N2");
        assertThat(outcome.action()).as("action N2 écartée par la contre-vérification").isNull();
        // Une action N0 avec marge nette n'entraîne aucune passe de contre-vérification.
        assertThat(InvestigationRunner.needsHighRiskVerification(outcome.investigation(),
                new InvestigationRunner.ProposedAction("kafka.get_consumer_lag", Map.of(), RiskLevel.N0, null, List.of())))
                .isFalse();
    }
}
