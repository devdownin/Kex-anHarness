// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Contrôle en lecture seule de la fraîcheur de la documentation indexée dans Argos RAG
 * ({@code GET /api/sources/argos-freshness}) par rapport au commit des manifestes en vigueur.
 *
 * <p>Activé par défaut dès que les manifestes ARGOS sont actifs et qu'une URL Argos RAG
 * ({@code rag-url} / {@code SPECTRALLM_URL}) est configurée ; totalement inerte si {@code rag-url}
 * est vide.</p>
 */
@ConfigurationProperties("kex.agent.argos.doc-freshness")
public record DocFreshnessProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("") String ragUrl,
        @DefaultValue("") String apiKey,
        @DefaultValue("argos_architecture") String collection,
        @DefaultValue("10s") Duration timeout,
        @DefaultValue("5m") Duration interval,
        @DefaultValue("true") boolean requireDex) {

    public DocFreshnessProperties {
        ragUrl = ragUrl == null ? "" : ragUrl.strip();
        apiKey = apiKey == null ? "" : apiKey.strip();
        collection = collection == null || collection.isBlank() ? "argos_architecture" : collection.strip();
        timeout = timeout == null || timeout.isNegative() || timeout.isZero() ? Duration.ofSeconds(10) : timeout;
        interval = interval == null || interval.isNegative() || interval.isZero() ? Duration.ofMinutes(5) : interval;
    }

    public boolean configured() {
        return enabled && !ragUrl.isBlank();
    }
}
