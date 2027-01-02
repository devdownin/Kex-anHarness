// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * Runbook structuré et versionné guidant {@link InvestigationRunner} sur les vérifications en
 * lecture seule à mener pour un type d'incident donné (ex. retard consommateur Kafka, tempête de
 * rééquilibrages, pic DLQ).
 *
 * <p>Porte sa date de dernière revue ({@code lastReviewedAt}) et sa durée de fraîcheur maximale
 * ({@code maxReviewAgeDays}) afin de signaler explicitement un runbook périmé au lieu de le suivre
 * à l'aveugle.
 */
public record InvestigationRunbook(String id, String title, List<String> triggerKeywords,
                                   List<CheckStep> steps, String eligibleCapability,
                                   LocalDate lastReviewedAt, int maxReviewAgeDays) {

    public static final int DEFAULT_MAX_REVIEW_AGE_DAYS = 90;

    public record CheckStep(int order, String description, String recommendedTool, boolean required) {
        public CheckStep {
            if (order < 1) {
                throw new IllegalArgumentException("L'ordre d'une étape doit être >= 1");
            }
            Objects.requireNonNull(description, "description");
        }
    }

    public InvestigationRunbook {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id de runbook requis");
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("titre de runbook requis");
        }
        triggerKeywords = triggerKeywords == null ? List.of() : List.copyOf(triggerKeywords);
        steps = steps == null ? List.of() : List.copyOf(steps);
        if (maxReviewAgeDays <= 0) {
            maxReviewAgeDays = DEFAULT_MAX_REVIEW_AGE_DAYS;
        }
    }

    /** Vrai si le runbook n'a jamais été revu ou a dépassé sa fenêtre de fraîcheur à {@code today}. */
    public boolean isStale(LocalDate today) {
        if (lastReviewedAt == null || today == null) {
            return true;
        }
        return lastReviewedAt.plusDays(maxReviewAgeDays).isBefore(today);
    }
}
