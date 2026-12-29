// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

/** Où en est une alerte, d'après ce que les cycles ont réellement mesuré. */
public enum AlertStatus {

    /** Vue par le dernier cycle qui a mesuré son processus. */
    ACTIVE,

    /**
     * Absente du dernier cycle, mais ce cycle ne permettait pas de conclure : processus non mesuré,
     * relevé incomplet, maintenance. Une absence non prouvée n'est pas une résolution.
     */
    UNCONFIRMED,

    /** Un cycle a mesuré le processus sans la revoir. */
    RESOLVED,

    /** Son processus n'est plus déclaré : elle ne sera jamais revue, ni confirmée résolue. */
    WITHDRAWN;

    boolean open() {
        return this == ACTIVE || this == UNCONFIRMED;
    }
}
