// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.time.Instant;
import java.util.List;

/**
 * Modèles immuables des missions guidées et des badges de maîtrise d'équipe : toute progression
 * repose sur des critères objectifs (outils observés, incertitudes déclarées, suite claire et
 * validation humaine), jamais sur le volume d'appels ou la vitesse.
 */
public final class MissionModels {

    private MissionModels() {
    }

    public enum MissionStage {
        FRAMED,
        COLLECTING,
        READY_FOR_REVIEW,
        VERIFIED
    }

    public record MissionTemplate(
            String id,
            String title,
            String summary,
            String category,
            List<String> steps,
            List<String> expectedEvidence,
            String promptTemplate) {
        public MissionTemplate {
            steps = steps == null ? List.of() : List.copyOf(steps);
            expectedEvidence = expectedEvidence == null ? List.of() : List.copyOf(expectedEvidence);
        }
    }

    public record MissionCriterion(String code, String label, boolean satisfied, String detail) {
    }

    public record MissionEvaluation(boolean eligible, int satisfiedCount, int totalCount,
                                    List<MissionCriterion> criteria) {
        public MissionEvaluation {
            criteria = criteria == null ? List.of() : List.copyOf(criteria);
        }
    }

    public record MissionRecord(
            String id,
            String tenant,
            String actor,
            String templateId,
            String templateTitle,
            String subject,
            String requestId,
            String requestOwner,
            MissionStage stage,
            MissionEvaluation evaluation,
            boolean hadToolFailure,
            boolean readOnlyObserved,
            String verificationNote,
            Instant createdAt,
            Instant updatedAt,
            Instant verifiedAt) {
    }

    public record MissionBadge(
            String id,
            String title,
            String description,
            boolean earned,
            Instant earnedAt,
            String evidence) {
    }

    public record TeamMissionSummary(
            String tenant,
            int verifiedCount,
            int activeCount,
            List<MissionBadge> badges,
            List<MissionRecord> missions) {
        public TeamMissionSummary {
            badges = badges == null ? List.of() : List.copyOf(badges);
            missions = missions == null ? List.of() : List.copyOf(missions);
        }
    }
}
