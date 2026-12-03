// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

/** Cycle de vie d'une hypothèse (§5.3 de la feuille de route Évolution 3). */
public enum HypothesisStatus {

    /** Formulée, aucune preuve encore. */
    PROPOSED,

    /** Des preuves la soutiennent, mais le score calculé reste sous le seuil. */
    SUPPORTED,

    /** Score calculé au-dessus du seuil, preuves sourcées, aucune réfutation majeure. */
    CONFIRMED,

    /** Une preuve contraire majeure l'écarte. */
    REFUTED,

    /** Budget épuisé sans qu'elle soit confirmée ni réfutée. */
    INCONCLUSIVE
}
