// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * La machine à états de la réconciliation (doc ARGOS, v3) : {@code PROPOSED → APPROVED → APPLYING →
 * APPLIED → VERIFIED}, avec refus, remplacement et échec. La table des transitions est ici et nulle
 * part ailleurs : une transition qui n'y est pas est refusée, quel que soit l'appelant.
 *
 * <p>L'application à Explorer ({@code APPLYING} et au-delà) vient avec l'action A2.6 ; ses
 * transitions sont déjà dans la table pour que les règles (approbateur distinct de l'exécutant,
 * reprise après échec) soient posées une fois, avant le code qui les emprunte.
 */
public enum ProposalState {
    PROPOSED, APPROVED, REJECTED, SUPERSEDED, APPLYING, APPLIED, VERIFIED, FAILED;

    private static final Map<ProposalState, Set<ProposalState>> NEXT = Map.of(
            PROPOSED, EnumSet.of(APPROVED, REJECTED, SUPERSEDED),
            APPROVED, EnumSet.of(APPLYING, SUPERSEDED),
            APPLYING, EnumSet.of(APPLIED, FAILED),
            APPLIED, EnumSet.of(VERIFIED, FAILED),
            // Une reprise repart d'APPLYING : la commande vers Explorer est idempotente (A2.5), un
            // second essai ne crée rien de plus.
            FAILED, EnumSet.of(APPLYING, SUPERSEDED),
            VERIFIED, EnumSet.of(SUPERSEDED),
            REJECTED, EnumSet.noneOf(ProposalState.class),
            SUPERSEDED, EnumSet.noneOf(ProposalState.class));

    public boolean canMoveTo(ProposalState next) {
        return NEXT.get(this).contains(next);
    }

    /** Ce qu'un manifeste plus récent remplace sans attendre : rien n'est en cours vers Explorer. */
    boolean replaceableWithoutApplying() {
        return this == PROPOSED || this == APPROVED;
    }
}
