// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.config.ActorIdentity;
import com.kex.agent.supervision.RiskLevel;
import com.kex.agent.supervision.StopReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** Le registre d'une fiche : seuil, verrous, sort de chaque preuve citée, incidents passés proches. */
class InvestigationLedgerTest {

    static final Map<String, Object> ALERT = Map.of("alert_name", "KafkaConsumerLagHigh",
            "labels", Map.of("topic", "orders-events"));

    @TempDir Path directory;
    InvestigationEngineTest.MutableClock clock;
    InvestigationEngine engine;
    EpisodicMemory memory;
    InvestigationLedgerController controller;
    final Principal alice = InvestigationControllerTest.operator("alice");
    String tenant;

    @BeforeEach
    void setUp() {
        clock = new InvestigationEngineTest.MutableClock(Instant.parse("2026-12-03T08:00:00Z"));
        HypothesisEngine hypotheses = new HypothesisEngine(0.85);
        engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory.resolve("inv")),
                hypotheses, owner -> InvestigationBudget.DEFAULT, Set.of(), clock);
        memory = new EpisodicMemory(new FileIncidentStore(new ObjectMapper(), directory.resolve("inc")), null,
                Duration.ofDays(30), clock);
        engine.onClosed((investigation, runbook, resolution, actor) -> memory.capture(investigation, runbook, resolution, actor));
        controller = new InvestigationLedgerController(engine, hypotheses, memory);
        tenant = ActorIdentity.tenantOf(alice);
    }

    ToolEnvelope success(String source) {
        return new ToolEnvelope(ToolEnvelope.Status.SUCCESS,
                new ToolEnvelope.Provenance(source, clock.instant(), 10L, RiskLevel.N0, false, List.of()),
                new ToolEnvelope.Coverage(StopReason.EXHAUSTED), Map.of(), false);
    }

    /** A cite deux appels réels, un identifiant inventé et un appel sous un autre nom d'outil ; B est réfutée. */
    String evaluated(String alertName) {
        String id = engine.ingest(tenant, "alertmanager", alertName, Map.of("topic", "orders-events"), ALERT)
                .investigation().id();
        engine.triage(tenant, id);
        engine.hypothesize(tenant, id, List.of(InvestigationEngineTest.open("A", List.of(), List.of()),
                InvestigationEngineTest.open("B", List.of(), List.of())));
        engine.record(tenant, id, "db.get_active_locks", success("pg"), true, 0);
        engine.record(tenant, id, "obs.query_metrics", success("prom"), true, 0);
        engine.record(tenant, id, "k8s.get_workload_health", success("k8s"), true, 0);
        engine.evaluate(tenant, id, List.of(
                new Hypothesis("A", "verrou", HypothesisStatus.PROPOSED, null, null, List.of(
                        InvestigationEngineTest.cite("EV-001", "db.get_active_locks"),
                        InvestigationEngineTest.cite("EV-002", "obs.query_metrics"),
                        InvestigationEngineTest.cite("EV-999", "db.get_active_locks"),
                        InvestigationEngineTest.cite("EV-003", "obs.query_metrics")), List.of(), List.of(), List.of()),
                InvestigationEngineTest.open("B", List.of(),
                        List.of(InvestigationEngineTest.cite("EV-003", "k8s.get_workload_health")))));
        return id;
    }

    @Test
    void chaque_preuve_citee_dit_si_elle_a_compte_et_sinon_pourquoi() {
        String id = evaluated("KafkaConsumerLagHigh");

        var ledger = controller.ledger(alice, id).getBody();

        assertThat(ledger.confidenceThreshold()).isEqualTo(0.85);
        var a = ledger.hypotheses().get(0);
        assertThat(a.hypothesisId()).isEqualTo("A");
        assertThat(a.blockers()).isEmpty();
        assertThat(a.evidence()).extracting(HypothesisEngine.EvidenceVerdict::counted).containsExactly(true, true, false, false);
        assertThat(a.evidence().get(2).ignoredReason()).isEqualTo("aucun appel enregistré sous cet identifiant");
        assertThat(a.evidence().get(3).ignoredReason()).contains("différent de l'outil appelé");
        var b = ledger.hypotheses().get(1);
        assertThat(b.blockers()).containsExactly("réfutée par une preuve");
        assertThat(b.evidence()).singleElement().satisfies(verdict -> {
            assertThat(verdict.role()).isEqualTo("refuting");
            assertThat(verdict.counted()).isTrue();
        });
    }

    @Test
    void les_incidents_passes_proches_sont_lies_sans_l_investigation_elle_meme() {
        String first = evaluated("KafkaConsumerLagHigh");
        engine.conclude(tenant, first, null, false);
        engine.confirm(tenant, first, true, "lag résorbé", null);
        clock.advance(Duration.ofHours(1));
        String second = evaluated("KafkaConsumerLagHigh");

        var linked = controller.ledger(alice, second).getBody().memory();

        assertThat(linked).singleElement().satisfies(incident -> {
            assertThat(incident.investigationId()).isEqualTo(first);
            assertThat(incident.reasons()).contains("même alerte");
        });
        assertThat(controller.ledger(alice, first).getBody().memory()).isEmpty();
        assertThat(controller.ledger(alice, "INV-inconnue").getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void un_appel_en_echec_ou_un_document_ne_compte_pas_et_le_dit() {
        var observations = List.of(
                new ToolObservation("EV-1", "t", "s", ToolEnvelope.Status.ERROR, clock.instant(), false, false, "X"),
                new ToolObservation("EV-2", "t", "s", ToolEnvelope.Status.SUCCESS, clock.instant(), false, false, "X"),
                new ToolObservation("EV-3", "t", "s", ToolEnvelope.Status.SUCCESS, clock.instant(), true, true, "X"),
                new ToolObservation("EV-4", "t", "s", ToolEnvelope.Status.SUCCESS, clock.instant(), true, false, "X"));
        var hypothesis = new Hypothesis("H", "h", HypothesisStatus.PROPOSED, null, "2020-01-01T00:00:00Z/2020-01-02T00:00:00Z",
                List.of(InvestigationEngineTest.cite("EV-1", "t"), InvestigationEngineTest.cite("EV-2", "t"),
                        InvestigationEngineTest.cite("EV-3", "t"), InvestigationEngineTest.cite("EV-4", "t"),
                        InvestigationEngineTest.cite("EV-4", "t")),
                List.of(), List.of(), List.of());

        assertThat(HypothesisEngine.verdicts(hypothesis, observations)).extracting(HypothesisEngine.EvidenceVerdict::ignoredReason)
                .containsExactly("appel en échec (ERROR)", "mesure non faite", "document : oriente, ne prouve pas",
                        "appel hors de la fenêtre de l'hypothèse", "appel déjà cité par cette hypothèse");
        var unreadable = new Hypothesis("H", "h", HypothesisStatus.PROPOSED, null, "n'importe quoi",
                List.of(InvestigationEngineTest.cite("EV-4", "t")), List.of(), List.of(), List.of());
        assertThat(HypothesisEngine.verdicts(unreadable, observations).getFirst().ignoredReason())
                .isEqualTo("fenêtre temporelle illisible");
    }
}
