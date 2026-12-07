// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.RiskLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvestigationControllerTest {

    @TempDir Path directory;

    InvestigationController controller() {
        return controller(null);
    }

    InvestigationController controller(InvestigationRunner runner) {
        engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), Clock.systemUTC());
        @SuppressWarnings("unchecked")
        ObjectProvider<InvestigationRunner> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(runner);
        return new InvestigationController(engine, provider, Runnable::run);
    }

    InvestigationEngine engine;

    @Test
    void lancer_la_boucle_repond_202_et_la_mene_hors_de_la_requete() {
        java.util.List<String> asked = new java.util.ArrayList<>();
        var controller = controller(null);
        var runner = new InvestigationRunner(engine, (owner, conversation, prompt, tools) -> {
            asked.add(owner);
            return new InvestigationRunner.Answer("{}", java.util.List.of(), 0);
        }, new ToolNaming(Set.of(), SreToolMapping.KAFKA_EXPLORER), Set.of(), Map.of(), 1, Clock.systemUTC());
        @SuppressWarnings("unchecked")
        ObjectProvider<InvestigationRunner> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(runner);
        controller = new InvestigationController(engine, provider, Runnable::run);
        Principal alice = operator("alice");
        String id = controller.open(alice, new InvestigationController.OpenRequest("alertmanager", "Lag", Map.of(), Map.of()))
                .getBody().investigation().id();

        var accepted = controller.run(alice, id);

        assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(accepted.getBody().state()).isEqualTo(InvestigationState.INGESTED);
        String tenant = com.kex.agent.config.ActorIdentity.tenantOf(alice);
        assertThat(asked).isNotEmpty().containsOnly(tenant);
        assertThat(engine.resume(tenant, id).orElseThrow().state()).isEqualTo(InvestigationState.ESCALATED);
        assertThatThrownBy(() -> new InvestigationController(engine, provider, Runnable::run).run(alice, id))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ESCALATED");
    }

    @Test
    void confirmer_clot_avec_lacteur_et_la_memoire_se_lit_puis_sefface() {
        var controller = controller(null);
        var memory = new EpisodicMemory(new FileIncidentStore(new ObjectMapper(), directory.resolve("inc")), null,
                java.time.Duration.ofDays(30), Clock.systemUTC());
        engine.onClosed((investigation, runbook, resolution, actor) -> memory.capture(investigation, runbook, resolution, actor));
        Principal alice = operator("alice");
        String tenant = com.kex.agent.config.ActorIdentity.tenantOf(alice);
        String id = controller.open(alice, new InvestigationController.OpenRequest("alertmanager", "Lag", Map.of("topic", "t"),
                Map.of())).getBody().investigation().id();
        driveToConfirming(tenant, id);

        assertThatThrownBy(() -> controller.confirm(alice, id, new InvestigationController.Confirmation(true, "", null)))
                .isInstanceOf(IllegalArgumentException.class);
        Investigation closed = controller.confirm(alice, id, new InvestigationController.Confirmation(true, "lag résorbé",
                "RB-1"));
        assertThat(closed.state()).isEqualTo(InvestigationState.CLOSED);
        assertThat(closed.events().getLast().reason()).isEqualTo("Confirmée par alice : lag résorbé");

        var memoryController = new InvestigationMemoryController(memory);
        assertThat(memoryController.list(alice)).singleElement()
                .extracting(IncidentRecord::runbookId).isEqualTo("RB-1");
        // Le validateur est l'opérateur authentifié, retenu tel quel et non relu dans le motif.
        assertThat(memoryController.list(alice).getFirst().validatedBy()).isEqualTo("alice");
        assertThat(memoryController.similar(alice, "Lag", null, java.util.List.of("topic=t"), 5)).singleElement()
                .satisfies(match -> assertThat(match.reasons()).contains("même alerte", "1 label(s) de périmètre en commun"));
        assertThat(memoryController.similar(operator("bob"), "Lag", null, null, 5)).isEmpty();
        assertThatThrownBy(() -> memoryController.similar(alice, null, null, java.util.List.of("topic"), 5))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("cle=valeur");
        assertThatThrownBy(() -> memoryController.similar(alice, " ", " ", null, 5))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("requis");
        String incident = EpisodicMemory.incidentId(id);
        assertThatThrownBy(() -> memoryController.forget(alice, incident, new InvestigationController.Reason(" ")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(memoryController.forget(operator("bob"), incident, new InvestigationController.Reason("RGPD"))
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(memoryController.forget(alice, incident, new InvestigationController.Reason("demande RGPD"))
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(memoryController.list(alice)).isEmpty();
        assertThat(memoryController.invalid(new IllegalArgumentException("x")).getStatus()).isEqualTo(400);
    }

    private void driveToConfirming(String tenant, String id) {
        engine.triage(tenant, id);
        engine.hypothesize(tenant, id, java.util.List.of(InvestigationEngineTest.open("A", java.util.List.of(), java.util.List.of()),
                InvestigationEngineTest.open("B", java.util.List.of(), java.util.List.of())));
        for (String tool : java.util.List.of("db.get_active_locks", "obs.query_metrics", "k8s.get_workload_health")) {
            engine.record(tenant, id, tool, new ToolEnvelope(ToolEnvelope.Status.SUCCESS, new ToolEnvelope.Provenance(
                    tool.substring(0, tool.indexOf('.')), java.time.Instant.now(), 1L, RiskLevel.N0, false, java.util.List.of()),
                    new ToolEnvelope.Coverage(com.kex.agent.supervision.StopReason.EXHAUSTED), Map.of(), false), true, 0);
        }
        engine.evaluate(tenant, id, java.util.List.of(
                InvestigationEngineTest.open("A", java.util.List.of(InvestigationEngineTest.cite("EV-001", "db.get_active_locks"),
                        InvestigationEngineTest.cite("EV-002", "obs.query_metrics")), java.util.List.of()),
                InvestigationEngineTest.open("B", java.util.List.of(), java.util.List.of(
                        InvestigationEngineTest.cite("EV-003", "k8s.get_workload_health")))));
        engine.conclude(tenant, id, null, false);
    }

    @Test
    void sans_boucle_configuree_le_lancement_est_refuse() {
        var controller = controller(null);
        Principal alice = operator("alice");
        String id = controller.open(alice, new InvestigationController.OpenRequest("alertmanager", "Lag", Map.of(), Map.of()))
                .getBody().investigation().id();
        assertThatThrownBy(() -> controller.run(alice, id)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Aucune boucle");
        assertThatThrownBy(() -> controller(null).run(alice, "absente")).isInstanceOf(IllegalStateException.class);
    }

    static Principal operator(String name) {
        return new UsernamePasswordAuthenticationToken(name, "n/a", java.util.List.of());
    }

    @Test
    void ouvrir_lister_lire_et_annuler_avec_lacteur_dans_la_piste() {
        var controller = controller();
        Principal alice = operator("alice");
        var request = new InvestigationController.OpenRequest("alertmanager", "KafkaConsumerLagHigh",
                Map.of("topic", "orders-events"), Map.of("total_lag", 86530));

        var created = controller.open(alice, request);
        var again = controller.open(alice, request);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        String id = created.getBody().investigation().id();
        assertThat(again.getBody().investigation().id()).isEqualTo(id);

        var rows = controller.list(alice);
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.alertName()).isEqualTo("KafkaConsumerLagHigh");
            assertThat(row.source()).isEqualTo("alertmanager");
            assertThat(row.state()).isEqualTo(InvestigationState.INGESTED);
            assertThat(row.hypotheses()).isZero();
        });
        assertThat(controller.get(alice, id).getBody().alert()).containsEntry("total_lag", 86530);

        Investigation cancelled = controller.cancel(alice, id, new InvestigationController.Reason("  alerte résolue  "));
        assertThat(cancelled.state()).isEqualTo(InvestigationState.CANCELLED);
        assertThat(cancelled.events().getLast().reason()).isEqualTo("Annulée par alice : alerte résolue");
    }

    @Test
    void un_autre_locataire_lit_404_et_les_erreurs_sont_des_problem_details() {
        var controller = controller();
        String id = controller.open(operator("alice"), new InvestigationController.OpenRequest("s", "Lag", null, null))
                .getBody().investigation().id();

        // Sans locataire déclaré, ActorIdentity rend un locataire propre à l'acteur.
        assertThat(controller.get(operator("bob"), id).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.list(operator("bob"))).isEmpty();

        var notFound = assertThatThrownBy(() -> controller.cancel(operator("bob"), id, new InvestigationController.Reason("x")))
                .isInstanceOf(IllegalArgumentException.class).actual();
        assertThat(controller.invalid((IllegalArgumentException) notFound).getStatus()).isEqualTo(404);

        var noReason = assertThatThrownBy(() -> controller.escalate(operator("alice"), id, new InvestigationController.Reason(" ")))
                .isInstanceOf(IllegalArgumentException.class).actual();
        assertThat(controller.invalid((IllegalArgumentException) noReason).getStatus()).isEqualTo(400);
        assertThatThrownBy(() -> controller.escalate(operator("alice"), id, null)).hasMessage("Un motif est requis");

        var refused = assertThatThrownBy(() -> controller.escalate(operator("alice"), id, new InvestigationController.Reason("bloqué")))
                .isInstanceOf(IllegalStateException.class).actual();
        var problem = controller.conflict((IllegalStateException) refused);
        assertThat(problem.getStatus()).isEqualTo(409);
        assertThat(problem.getDetail()).contains("Transition refusée");
    }
}
