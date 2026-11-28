// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Contexte de délégation A2A : garantit dès P0 la prévention des boucles ({@code A -> B -> A}) et
 * le respect de la profondeur maximale de délégation ({@code maxDepth}).
 */
public record A2aDelegationContext(
        String correlationId,
        int hopCount,
        int maxDepth,
        List<String> visitedAgents) {

    public static final String HEADER_CORRELATION_ID = "X-Correlation-Id";
    public static final String HEADER_HOP_COUNT = "X-Kex-A2A-Hop-Count";
    public static final String HEADER_MAX_DEPTH = "X-Kex-A2A-Max-Depth";
    public static final String HEADER_VISITED = "X-Kex-A2A-Visited";

    public A2aDelegationContext {
        correlationId = (correlationId == null || correlationId.isBlank())
                ? UUID.randomUUID().toString() : correlationId.trim();
        if (hopCount < 0) throw new IllegalArgumentException("hopCount doit être positif ou nul");
        if (maxDepth < 1) throw new IllegalArgumentException("maxDepth doit être au moins 1");
        visitedAgents = visitedAgents == null ? List.of() : List.copyOf(visitedAgents);
    }

    public static A2aDelegationContext root(String selfAgentId, int maxDepth) {
        return new A2aDelegationContext(UUID.randomUUID().toString(), 0, maxDepth,
                selfAgentId == null || selfAgentId.isBlank() ? List.of() : List.of(selfAgentId.trim()));
    }

    /**
     * Vérifie que la délégation vers {@code targetAgentId} ne crée pas de boucle et ne dépasse pas
     * {@code maxDepth}, puis retourne le contexte incrémenté pour l'appel sortant.
     */
    public A2aDelegationContext nextHop(String selfAgentId, String targetAgentId) {
        if (targetAgentId == null || targetAgentId.isBlank()) {
            throw new IllegalArgumentException("Identifiant d'agent cible manquant");
        }
        String target = targetAgentId.trim();
        String self = selfAgentId == null ? "" : selfAgentId.trim();
        if (!self.isEmpty() && self.equalsIgnoreCase(target)) {
            throw new A2aDelegationLoopException("Auto-délégation A2A refusée vers '" + target + "'");
        }
        if (visitedAgents.stream().anyMatch(v -> v.equalsIgnoreCase(target))) {
            throw new A2aDelegationLoopException(
                    "Boucle de délégation A2A détectée : '" + target + "' figure déjà dans la chaîne " + visitedAgents);
        }
        if (hopCount >= maxDepth) {
            throw new A2aDelegationLoopException(
                    "Profondeur maximale de délégation A2A atteinte (" + hopCount + "/" + maxDepth + ")");
        }
        List<String> nextVisited = new ArrayList<>(visitedAgents);
        if (!self.isEmpty() && nextVisited.stream().noneMatch(v -> v.equalsIgnoreCase(self))) {
            nextVisited.add(self);
        }
        nextVisited.add(target);
        return new A2aDelegationContext(correlationId, hopCount + 1, maxDepth, nextVisited);
    }

    public Map<String, String> toHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(HEADER_CORRELATION_ID, correlationId);
        headers.put(HEADER_HOP_COUNT, String.valueOf(hopCount));
        headers.put(HEADER_MAX_DEPTH, String.valueOf(maxDepth));
        if (!visitedAgents.isEmpty()) {
            headers.put(HEADER_VISITED, String.join(",", visitedAgents));
        }
        return Map.copyOf(headers);
    }
}
