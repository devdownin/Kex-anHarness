// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.List;

import com.kex.agent.config.RoutingDecision;

/**
 * Réponse de l'assistant SQL : distingue explicitement le statut de validation ({@code VALID},
 * {@code INVALID}, {@code UNAVAILABLE}) et ne laisse jamais entendre qu'une requête est valide sans
 * exécution effective du validateur MCP configuré.
 */
public record KafkaSqlAssistResponse(
        String conversationId,
        String dialect,
        String sql,
        String explanation,
        boolean validated,
        String validationStatus,
        String validationOutput,
        int attempts,
        List<String> uncertainties,
        String nextAction,
        RoutingDecision routing) {

    public KafkaSqlAssistResponse {
        uncertainties = uncertainties == null ? List.of() : List.copyOf(uncertainties);
    }
}
