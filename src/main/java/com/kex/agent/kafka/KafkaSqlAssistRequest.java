// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.Locale;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Demande d'assistance SQL gouvernée (Lot B d'ADR-P4) : l'agent génère la requête et ses
 * incertitudes, puis seul le serveur tente la validation en lecture seule sans jamais exécuter de
 * DDL/DML.
 */
public record KafkaSqlAssistRequest(
        @Size(max = 128) String conversationId,
        @NotBlank @Size(max = 4000) String question,
        @Size(max = 12000) String catalogContext,
        @Pattern(
                regexp = "(?i)FLINK_SQL|KSQLDB|SQL",
                message = "Le dialecte doit être FLINK_SQL, KSQLDB ou SQL")
        String dialect) {

    public String effectiveDialect() {
        return (dialect == null || dialect.isBlank())
                ? "FLINK_SQL"
                : dialect.strip().toUpperCase(Locale.ROOT);
    }
}
