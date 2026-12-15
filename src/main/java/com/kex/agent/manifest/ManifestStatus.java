// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

/**
 * Où en est un manifeste reçu. Seuls les deux états de la réception existent ici : la validation
 * humaine ({@code APPROVED}…) viendra avec la configuration de la supervision (A2.3), et un état
 * qu'aucun code n'atteint ne serait qu'une promesse.
 */
public enum ManifestStatus {

    /** Reçu, empreinte vérifiée, le plus récent de son composant ; rien n'en découle encore. */
    PENDING,

    /** Un manifeste publié plus tard pour le même composant le remplace ; gardé pour l'historique. */
    SUPERSEDED
}
