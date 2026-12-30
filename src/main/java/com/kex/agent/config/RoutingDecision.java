// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.List;

/**
 * Décision explicable produite par {@link RoutingChatModel} pour un tour de modèle : profil demandé,
 * profil résolu, destination choisie, éventuelle bascule, candidats écartés par manque de capacité
 * et motif.
 */
public record RoutingDecision(
        String requestedTask,
        String resolvedTask,
        String endpoint,
        String provider,
        String model,
        boolean fallbackUsed,
        List<String> skippedEndpoints,
        String reason,
        /** Fenêtre déclarée de l'endpoint ; {@code null} quand la configuration ne la dit pas. */
        Integer maxContextTokens) {

    public RoutingDecision {
        skippedEndpoints = skippedEndpoints == null ? List.of() : List.copyOf(skippedEndpoints);
    }

    public RoutingDecision(String requestedTask, String resolvedTask, String endpoint, String provider, String model,
                           boolean fallbackUsed, List<String> skippedEndpoints, String reason) {
        this(requestedTask, resolvedTask, endpoint, provider, model, fallbackUsed, skippedEndpoints, reason, null);
    }
}
