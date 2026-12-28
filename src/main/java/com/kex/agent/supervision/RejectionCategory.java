// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

/**
 * Taxonomie fermée des motifs de refus opérateur ({@code argos-rejection-feedback/v1}).
 *
 * <p>Permet d'exploiter les refus terrain (notamment saisis en un geste depuis Argos Pocket) sans
 * devoir interpréter du texte libre : recalibrage d'ENF vers Argos Architect
 * ({@link #THRESHOLD_MISCALIBRATED}), curation de compétences et contre-exemples DPO vers Argos RAG
 * ({@link #FALSE_POSITIVE}, {@link #WRONG_ROOT_CAUSE}).
 */
public enum RejectionCategory {
    FALSE_POSITIVE("Faux positif"),
    THRESHOLD_MISCALIBRATED("Seuil mal calibré"),
    PLANNED_MAINTENANCE("Maintenance planifiée"),
    WRONG_ROOT_CAUSE("Mauvaise cause racine"),
    OTHER("Autre motif");

    private final String label;

    RejectionCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
