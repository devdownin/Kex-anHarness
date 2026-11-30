// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.kex.agent.agent.AgentEvent;
import com.kex.agent.workspace.MissionModels.MissionRecord;
import com.kex.agent.workspace.MissionModels.MissionStage;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MissionEvaluatorTest {

    private static final Instant NOW = Instant.parse("2026-11-30T10:00:00Z");

    @Test
    void evalue_les_quatre_criteres_de_preuves_de_facon_deterministe() {
        String reportJson = "{\"kind\":\"result\",\"observations\":\"3 partitions actives\",\"uncertainties\":\"Lag non mesuré sur P2\",\"nextAction\":\"Contrôler le consommateur orders\"}";
        var turn = new WorkspaceRequest.Turn("agent", reportJson, true, List.of(), null,
                List.of(new AgentEvent.ToolCall("kex_topic_info", 42, false)),
                NOW, new WorkspaceResultContract.Report(reportJson, List.of(), List.of()));
        var request = new WorkspaceRequest(UUID.randomUUID().toString(), 1, "Mission topic", "conv-1",
                "COMPLETE", NOW, List.of(turn), List.of(new AgentEvent.ToolCall("kex_topic_info", 42, false)), null, null);

        var review = MissionEvaluator.evaluate(request, false, name -> "kex_topic_info".equals(name));
        assertThat(review.evaluation().eligible()).isTrue();
        assertThat(review.evaluation().satisfiedCount()).isEqualTo(3);
        assertThat(review.readOnlyObserved()).isTrue();
        assertThat(review.hadToolFailure()).isFalse();
        assertThat(review.suggestedStage()).isEqualTo(MissionStage.READY_FOR_REVIEW);

        var verified = MissionEvaluator.evaluate(request, true, name -> "kex_topic_info".equals(name));
        assertThat(verified.evaluation().satisfiedCount()).isEqualTo(4);
        assertThat(verified.suggestedStage()).isEqualTo(MissionStage.VERIFIED);
    }

    @Test
    void refuse_l_eligibilite_sans_outil_ou_sans_incertitudes_ni_prochaine_action() {
        var missingTools = new WorkspaceRequest(UUID.randomUUID().toString(), 1, "Sans outil", "c",
                "COMPLETE", NOW, List.of(new WorkspaceRequest.Turn("agent",
                        "{\"kind\":\"result\",\"observations\":\"ok\",\"uncertainties\":\"aucune\",\"nextAction\":\"ras\"}",
                        true, List.of(), null)),
                List.of(), null, null);
        assertThat(MissionEvaluator.evaluate(missingTools, false, n -> true).evaluation().eligible()).isFalse();

        var missingFields = new WorkspaceRequest(UUID.randomUUID().toString(), 1, "Incomplet", "c",
                "ERROR", NOW, List.of(new WorkspaceRequest.Turn("agent", "Erreur brute", true, List.of(), "timeout")),
                List.of(new AgentEvent.ToolCall("kex_consumer_lag", 50, true)), null, null);
        var assessment = MissionEvaluator.evaluate(missingFields, true, n -> true);
        assertThat(assessment.evaluation().eligible()).isFalse();
        assertThat(assessment.hadToolFailure()).isTrue();
        assertThat(assessment.suggestedStage()).isEqualTo(MissionStage.READY_FOR_REVIEW);
    }

    @Test
    void attribue_les_cinq_badges_d_equipe_sans_classement_individuel() {
        var eval = MissionEvaluator.initialEvaluation();
        List<MissionRecord> team = List.of(
                verified("1", "understand-topic", "alice", "orders", false, true, NOW),
                verified("2", "diagnose-incident", "bob", "payments", true, true, NOW.plusSeconds(60)),
                verified("3", "verify-schema-evolution", "alice", "users-v2", false, false, NOW.plusSeconds(120)),
                verified("4", "understand-topic", "carol", "dlq", false, true, NOW.plusSeconds(180)),
                verified("5", "diagnose-incident", "bob", "retry", false, true, NOW.plusSeconds(240)));

        var badges = MissionEvaluator.badges(team);
        assertThat(badges).hasSize(5);
        assertThat(badges).allSatisfy(badge -> {
            assertThat(badge.earned()).isTrue();
            assertThat(badge.earnedAt()).isNotNull();
            assertThat(badge.evidence()).isNotBlank();
        });

        var emptyBadges = MissionEvaluator.badges(List.of());
        assertThat(emptyBadges).hasSize(5).noneMatch(MissionModels.MissionBadge::earned);

        assertThat(eval.totalCount()).isEqualTo(4);
        assertThat(eval.satisfiedCount()).isZero();
    }

    private static MissionRecord verified(String suffix, String templateId, String actor, String subject,
                                          boolean hadFailure, boolean readOnly, Instant at) {
        return new MissionRecord("00000000-0000-0000-0000-00000000000" + suffix, "team", actor, templateId,
                MissionCatalog.find(templateId).orElseThrow().title(), subject, UUID.randomUUID().toString(),
                "owner", MissionStage.VERIFIED, MissionEvaluator.initialEvaluation(),
                hadFailure, readOnly, "vérifié", at.minusSeconds(30), at, at);
    }
}
