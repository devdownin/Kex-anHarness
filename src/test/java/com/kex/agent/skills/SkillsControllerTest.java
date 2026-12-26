// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.skills;

import java.security.Principal;
import java.time.Instant;
import java.util.List;

import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.supervision.SupervisionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class SkillsControllerTest {

    private final SkillsService service = mock(SkillsService.class);
    private final SkillCurator curator = mock(SkillCurator.class);
    private final SkillProbeService probes = mock(SkillProbeService.class);
    private final SupervisionService supervision = mock(SupervisionService.class);
    private final Principal principal = () -> "admin";
    private SkillsController controller;

    @BeforeEach
    void setUp() {
        controller = new SkillsController(service, curator, probes, supervision);
    }

    @Test
    void controller_delegates_propose_approve_and_reject() {
        LearningEntry entry = new LearningEntry("s-1", "admin", "SKILL", "Check Lag", "Markdown", "Evidence",
                "conv-1", Instant.now(), "PENDING", null, null, null);
        LearningEntry approved = new LearningEntry("s-1", "admin", "SKILL", "Check Lag", "Markdown", "Evidence",
                "conv-1", Instant.now(), "APPROVED", "admin", Instant.now(), "Good");

        given(service.list("admin")).willReturn(List.of(entry));
        given(service.propose("admin", "Check Lag", "Markdown", "Evidence", "conv-1", null,
                SkillScope.DOMAIN, List.of("lag"))).willReturn(entry);
        given(service.review("s-1", true, "admin", "Good")).willReturn(approved);
        given(service.review("s-1", false, "admin", "Bad")).willReturn(entry);

        assertThat(controller.list(principal)).containsExactly(entry);

        SkillsController.Proposal proposal = new SkillsController.Proposal("Check Lag", "Markdown", "Evidence", "conv-1",
                SkillScope.DOMAIN, List.of("lag"));
        assertThat(controller.propose(proposal, principal)).isEqualTo(entry);
        verify(supervision).auditAction("admin", "Compétence proposée", "s-1");

        SkillsController.Review reviewApprove = new SkillsController.Review("Good");
        assertThat(controller.approve("s-1", reviewApprove, principal)).isEqualTo(approved);
        verify(supervision).auditAction("admin", "Compétence approuvée", "s-1 : Good");

        SkillsController.Review reviewReject = new SkillsController.Review("Bad");
        assertThat(controller.reject("s-1", reviewReject, principal)).isEqualTo(entry);
        verify(supervision).auditAction("admin", "Compétence rejetée", "s-1 : Bad");
    }

    /** Transverse, sans locataire à passer : voir la javadoc de {@link SkillsController#reviewQueue}. */
    @Test
    void review_queue_delegates_to_pending_reviews_across_owners() {
        LearningEntry entry = new LearningEntry("s-2", "ops-console", "SKILL", "Check Lag", "Markdown",
                "Evidence", "conv-1", Instant.now(), "PENDING", null, null, null);
        given(service.pendingReviews()).willReturn(List.of(entry));

        assertThat(controller.reviewQueue()).containsExactly(entry);
    }

    @Test
    void le_catalogue_utilisateur_utilise_les_competences_valides_du_locataire() {
        given(service.ranked("admin")).willReturn(List.of());
        assertThat(controller.available(principal)).isEmpty();
        verify(service).ranked("admin");
    }

    @Test
    void le_rejeu_est_delegue_sous_l_identite_de_l_appelant_et_audite() {
        LearningEntry entry = new LearningEntry("s-3", "ops-console", "SKILL", "Check Lag", "Markdown",
                "Evidence", null, Instant.now(), "PENDING", null, null, null);
        given(probes.probe("s-3", "Le lag de billing ?", 1, "admin")).willReturn(entry);
        given(probes.probe("s-3", "Le lag de billing ?", 3, "admin")).willReturn(entry);

        assertThat(controller.probe("s-3", new SkillsController.ProbeRequest("Le lag de billing ?", null), principal))
                .isEqualTo(entry);
        assertThat(controller.probe("s-3", new SkillsController.ProbeRequest("Le lag de billing ?", 3), principal))
                .isEqualTo(entry);
        verify(probes).probe("s-3", "Le lag de billing ?", 1, "admin");
        verify(supervision, org.mockito.Mockito.times(2)).auditAction("admin", "Compétence rejouée", "s-3");
    }

    @Test
    void le_rejeu_groupe_est_delegue_et_audite_avec_toutes_les_competences() {
        LearningEntry entry = new LearningEntry("s-3", "ops-console", "SKILL", "Check Lag", "Markdown",
                "Evidence", null, Instant.now(), "PENDING", null, null, null);
        given(probes.probeTogether(java.util.List.of("s-3", "s-4"), "Le lag ?", 1, "admin"))
                .willReturn(java.util.List.of(entry));

        assertThat(controller.probeTogether(new SkillsController.TogetherRequest(java.util.List.of("s-3", "s-4"),
                "Le lag ?", null), principal)).containsExactly(entry);
        verify(supervision).auditAction("admin", "Compétences rejouées ensemble", "s-3, s-4");
    }

    @Test
    void le_rejeu_avec_contrat_transmet_le_contrat_et_promotion_check_evalue_la_porte() {
        LearningEntry entry = new LearningEntry("s-5", "ops-console", "SKILL", "Check Lag", "Markdown",
                "Evidence", null, Instant.now(), "PENDING", null, null, null);
        given(probes.probe("s-5", "Le lag ?", 2, "admin", "cause", List.of("db_locks"), "fast", "contains:verrou"))
                .willReturn(entry);
        given(service.pending("s-5")).willReturn(entry);
        given(service.precedents("s-5")).willReturn(List.of());

        var req = new SkillsController.ProbeRequest("Le lag ?", 2, "cause", List.of("db_locks"), "fast",
                "contains:verrou");
        assertThat(controller.probe("s-5", req, principal)).isEqualTo(entry);
        verify(probes).probe("s-5", "Le lag ?", 2, "admin", "cause", List.of("db_locks"), "fast", "contains:verrou");

        var check = controller.promotionCheck("s-5");
        assertThat(check.skillId()).isEqualTo("s-5");
        assertThat(check.advisoryOnly()).isTrue();
        assertThat(check.decision().accepted()).isFalse();
    }
}
