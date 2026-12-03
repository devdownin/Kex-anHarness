// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Une preuve : ce qu'un outil a renvoyé, et d'où. Un passage documentaire (runbook, post-mortem,
 * recherche SpectraLLM) n'en est pas une : il décrit un incident passé, pas l'état observé ; il
 * oriente les hypothèses sans entrer dans cette liste.
 *
 * <p>Les noms JSON sont posés par {@code @JsonProperty} et non par une stratégie de nommage : les
 * annotations de {@code jackson-annotations} sont lues par Jackson 2 comme par Jackson 3, une
 * stratégie de {@code databind} n'est lue que par celui qui l'a déclarée.
 */
public record Evidence(@JsonProperty("evidence_id") String evidenceId, String source, String tool, String query,
                       String observation) {

    public Evidence {
        if (tool == null || tool.isBlank()) {
            throw new IllegalArgumentException("Une preuve cite l'outil qui l'a produite");
        }
        if (observation == null || observation.isBlank()) {
            throw new IllegalArgumentException("Une preuve porte une observation");
        }
    }
}
