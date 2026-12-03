// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Ce que le harnais a vu d'un appel d'outil, sous l'identifiant de preuve qu'il lui a donné. Le modèle
 * cite cet identifiant ; le {@link HypothesisEngine} ne compte une preuve que si elle renvoie à une
 * observation enregistrée ici. Une preuve inventée, ou attribuée à un appel en échec, ne pèse donc rien.
 *
 * @param measured {@code false} quand la mesure a échoué (§5.5) : ni pour ni contre
 * @param documentary passage documentaire (runbook, post-mortem, recherche) : oriente, ne prouve pas
 */
public record ToolObservation(@JsonProperty("evidence_id") String evidenceId,
                              String tool,
                              String source,
                              ToolEnvelope.Status status,
                              @JsonProperty("executed_at") Instant executedAt,
                              boolean measured,
                              boolean documentary,
                              @JsonProperty("stop_reason") String stopReason) {

    public ToolObservation {
        if (evidenceId == null || evidenceId.isBlank() || tool == null || tool.isBlank() || status == null
                || executedAt == null) {
            throw new IllegalArgumentException("Une observation porte un identifiant, un outil, un statut et une date");
        }
        source = source == null || source.isBlank() ? tool : source;
    }

    /** Vrai quand cette observation peut peser dans un score : appel réussi, mesure faite, pas un document. */
    public boolean countable() {
        return status == ToolEnvelope.Status.SUCCESS && measured && !documentary;
    }
}
