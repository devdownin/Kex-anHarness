// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Contrat d'une hypothèse (§5.3). Le score de confiance est celui que le harnais calcule à partir de
 * la fiche, jamais celui que le modèle déclare : {@code null} tant qu'il n'a pas été calculé, ce qui
 * se distingue d'un score nul. Les invariants posés ici sont ceux qui ne dépendent d'aucun réglage —
 * le seuil lui-même est un paramètre du moteur.
 */
public record Hypothesis(@JsonProperty("hypothesis_id") String hypothesisId,
                         String statement,
                         HypothesisStatus status,
                         @JsonProperty("confidence_score") Double confidenceScore,
                         @JsonProperty("time_window") String timeWindow,
                         @JsonProperty("supporting_evidence") List<Evidence> supportingEvidence,
                         @JsonProperty("refuting_evidence") List<Evidence> refutingEvidence,
                         @JsonProperty("alternative_ruled_out") List<RuledOut> alternativeRuledOut,
                         @JsonProperty("missing_checks") List<String> missingChecks) {

    /** Une hypothèse concurrente écartée, et pourquoi. */
    public record RuledOut(@JsonProperty("hypothesis_id") String hypothesisId, String reason) {
        public RuledOut {
            if (hypothesisId == null || hypothesisId.isBlank() || reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("Une hypothèse écartée dit laquelle, et pourquoi");
            }
        }
    }

    public Hypothesis {
        if (hypothesisId == null || hypothesisId.isBlank()) {
            throw new IllegalArgumentException("Une hypothèse porte un identifiant");
        }
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException("Une hypothèse porte un énoncé");
        }
        if (status == null) {
            throw new IllegalArgumentException("Une hypothèse porte un statut");
        }
        if (confidenceScore != null && (confidenceScore.isNaN() || confidenceScore < 0.0 || confidenceScore > 1.0)) {
            throw new IllegalArgumentException("Un score de confiance est compris entre 0 et 1");
        }
        supportingEvidence = supportingEvidence == null ? List.of() : List.copyOf(supportingEvidence);
        refutingEvidence = refutingEvidence == null ? List.of() : List.copyOf(refutingEvidence);
        alternativeRuledOut = alternativeRuledOut == null ? List.of() : List.copyOf(alternativeRuledOut);
        missingChecks = missingChecks == null ? List.of() : List.copyOf(missingChecks);
        // Une confirmation sans score calculé ni preuve serait l'affirmation non étayée que l'ADR-02
        // exclut ; une réfutation sans preuve contraire, une opinion.
        if (status == HypothesisStatus.CONFIRMED && (confidenceScore == null || supportingEvidence.isEmpty())) {
            throw new IllegalArgumentException("Une hypothèse confirmée porte un score calculé et des preuves");
        }
        if (status == HypothesisStatus.REFUTED && refutingEvidence.isEmpty()) {
            throw new IllegalArgumentException("Une hypothèse réfutée porte la preuve qui la réfute");
        }
    }
}
