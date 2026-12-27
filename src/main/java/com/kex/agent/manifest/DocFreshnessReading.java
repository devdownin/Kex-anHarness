// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Instant;
import java.util.List;

/**
 * Verdict de fraîcheur documentaire pour un composant disposant d'un manifeste actif.
 *
 * <p>Un état illisible côté Argos RAG produit toujours {@link Status#UNKNOWN} — jamais
 * {@link Status#MISSING} ni {@link Status#FRESH}.
 */
public record DocFreshnessReading(
        String componentId,
        String expectedCommit,
        String indexedCommit,
        List<String> docTypes,
        int documentCount,
        Status status,
        Instant checkedAt,
        String reason) {

    public enum Status {
        FRESH,
        STALE,
        MISSING,
        UNKNOWN
    }
}
