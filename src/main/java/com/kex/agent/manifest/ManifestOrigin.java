// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

/** Par où un manifeste est arrivé : la même pièce peut arriver par deux chemins, seul le premier compte. */
public enum ManifestOrigin {

    /** {@code POST /api/agent/supervision/manifests}. */
    API,

    /** L'événement « manifeste publié » du topic {@code argos.manifests.published}. */
    EVENT,

    /** Relu dans le dépôt des manifestes, au démarrage ou à la demande. */
    CATCH_UP
}
