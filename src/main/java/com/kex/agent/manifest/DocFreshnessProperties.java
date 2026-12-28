// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Contrôle périodique de la fraîcheur documentaire dans Argos RAG ({@code SpectraLLM}) par rapport
 * aux manifestes de supervision en vigueur. Éteint par défaut ; strictement lecture seule.
 *
 * @param enabled    active la sonde et la jauge Prometheus {@code kex.argos.doc.freshness.components}
 * @param ragUrl     URL de base d'Argos RAG (ex. {@code http://spectra-api:8080})
 * @param apiKey     clé {@code X-API-Key} transmise à Argos RAG (facultative hors production)
 * @param collection collection interrogée dans Argos RAG ({@code argos_architecture} par défaut)
 * @param timeout    délai maximal par appel HTTP vers Argos RAG
 * @param interval   intervalle entre deux contrôles automatiques
 */
@ConfigurationProperties("kex.argos.doc-freshness")
public record DocFreshnessProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String ragUrl,
        @DefaultValue("") String apiKey,
        @DefaultValue("argos_architecture") String collection,
        @DefaultValue("10s") Duration timeout,
        @DefaultValue("2m") Duration interval) {
}
