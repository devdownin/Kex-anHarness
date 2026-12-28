// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RejectionFeedbackServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-27T21:00:00Z");

    private static Decision decision(String id, String processId, Capability capability) {
        return new Decision(id, "cycle-1", "anom-1", processId, "Orders", capability,
                "obj", "ctx", "Redémarrer", List.of(), "Faible", 0.8,
                DecisionStatus.REJECTED, "Refusée", "policy-v1", "corr-1",
                "alice", NOW, NOW, null);
    }

    @Test
    void le_motif_formate_la_categorie_sans_casser_la_retrocompatibilite() {
        var sansCategorie = new RejectionRequest("juste un texte");
        assertThat(sansCategorie.category()).isNull();
        assertThat(sansCategorie.formattedReason()).isEqualTo("juste un texte");

        var avecCategorieEtTexte = new RejectionRequest("  seuil trop bas  ", RejectionCategory.THRESHOLD_MISCALIBRATED);
        assertThat(avecCategorieEtTexte.formattedReason()).isEqualTo("[THRESHOLD_MISCALIBRATED] seuil trop bas");

        var avecCategorieSeule = new RejectionRequest(" ", RejectionCategory.FALSE_POSITIVE);
        assertThat(avecCategorieSeule.formattedReason()).isEqualTo("[FALSE_POSITIVE] Faux positif");

        var dejaPrefixe = new RejectionRequest("[OTHER] déjà tagué", RejectionCategory.OTHER);
        assertThat(dejaPrefixe.formattedReason()).isEqualTo("[OTHER] déjà tagué");
    }

    @Test
    void enregistre_les_refus_structurees_incremente_micrometer_et_extrait_les_candidats_de_recalibrage() {
        var registry = new SimpleMeterRegistry();
        var service = new RejectionFeedbackService(Clock.fixed(NOW, ZoneOffset.UTC), registry);

        service.record(null, RejectionCategory.FALSE_POSITIVE, "ignoré", "alice");
        service.record(decision("d1", "orders-pipeline", Capability.RESTART_CONSUMER),
                RejectionCategory.THRESHOLD_MISCALIBRATED, "Seuil trop bas en batch", "alice");
        service.record(decision("d2", "orders-pipeline", Capability.RESTART_CONSUMER),
                RejectionCategory.THRESHOLD_MISCALIBRATED, "Toujours trop bas", "bob");
        service.record(decision("d3", "billing-pipeline", Capability.NOTIFY),
                RejectionCategory.FALSE_POSITIVE, "Pic normal", "alice");
        service.record(decision("d4", "billing-pipeline", null),
                null, "Sans catégorie", "alice");

        var summary = service.summary();
        assertThat(summary.schema()).isEqualTo("argos-rejection-feedback/v1");
        assertThat(summary.totalRejections()).isEqualTo(4);
        assertThat(summary.byCategory()).containsEntry(RejectionCategory.THRESHOLD_MISCALIBRATED, 2);
        assertThat(summary.byCategory()).containsEntry(RejectionCategory.FALSE_POSITIVE, 1);
        assertThat(summary.byCategory()).containsEntry(RejectionCategory.OTHER, 1);
        assertThat(summary.byCapability()).containsEntry("RESTART_CONSUMER", 2);
        assertThat(summary.byCapability()).containsEntry("UNKNOWN", 1);

        assertThat(summary.recalibrationCandidates()).hasSize(1);
        var candidate = summary.recalibrationCandidates().getFirst();
        assertThat(candidate.processId()).isEqualTo("orders-pipeline");
        assertThat(candidate.capability()).isEqualTo("RESTART_CONSUMER");
        assertThat(candidate.count()).isEqualTo(2);
        assertThat(candidate.lastAt()).isEqualTo(NOW);

        assertThat(registry.get("kex.supervision.rejections")
                .tag("category", "THRESHOLD_MISCALIBRATED")
                .tag("capability", "RESTART_CONSUMER")
                .counter().count()).isEqualTo(2.0);
        assertThat(service.recent()).hasSize(4);
    }

    @Test
    void le_controleur_alimente_la_synthese_et_reste_fonctionnel_sans_service_de_feedback() {
        SupervisionService supervision = mock(SupervisionService.class);
        WebhookNotifier notifier = mock(WebhookNotifier.class);
        var feedback = new RejectionFeedbackService(Clock.fixed(NOW, ZoneOffset.UTC), (io.micrometer.core.instrument.MeterRegistry) null);
        var controller = new SupervisionController(supervision, notifier, feedback);

        Decision rejected = decision("d1", "orders-pipeline", Capability.RESTART_CONSUMER);
        when(supervision.reject("d1", "[THRESHOLD_MISCALIBRATED] Trop sensible", "alice")).thenReturn(rejected);
        var principal = new UsernamePasswordAuthenticationToken("alice", "n/a");

        Decision result = controller.reject("d1",
                new RejectionRequest("Trop sensible", RejectionCategory.THRESHOLD_MISCALIBRATED), principal);

        assertThat(result).isSameAs(rejected);
        verify(supervision).reject("d1", "[THRESHOLD_MISCALIBRATED] Trop sensible", "alice");
        assertThat(controller.feedbackSummary().totalRejections()).isEqualTo(1);
        assertThat(controller.feedbackSummary().recalibrationCandidates()).hasSize(1);

        var sansFeedback = new SupervisionController(supervision, notifier);
        assertThat(sansFeedback.feedbackSummary().totalRejections()).isZero();
        assertThat(sansFeedback.feedbackSummary().schema()).isEqualTo("argos-rejection-feedback/v1");
    }
}
