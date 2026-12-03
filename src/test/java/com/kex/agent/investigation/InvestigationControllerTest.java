// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvestigationControllerTest {

    @TempDir Path directory;

    InvestigationController controller() {
        return new InvestigationController(new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), Clock.systemUTC()));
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
