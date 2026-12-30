// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Duration;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Les missions d'architecture : l'agent pilote Argos Architect étape par étape. Désactivées par défaut,
 * parce qu'elles envoient des passages de code au modèle et qu'elles coûtent.
 *
 * @param enabled       ouvre {@code /api/agent/architect/missions}
 * @param connection    la connexion MCP d'Argos Architect
 * @param task          le profil de routage du modèle, voir {@code kex.agent.llm.routing}
 * @param maxConcurrent missions menées en même temps par cette instance
 * @param maxSteps      arrêt de sûreté, au-delà de ce qu'une mission normale demande
 * @param retryDelay    attente avant de redemander une analyse encore en cours côté Argos Architect
 */
@Validated
@ConfigurationProperties("kex.agent.architect-mission")
public record ArchitectMissionProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("myarchitec") String connection,
        @DefaultValue("REASONING") String task,
        @DefaultValue("2") @Min(1) int maxConcurrent,
        @DefaultValue("600") @Min(1) int maxSteps,
        @DefaultValue("5s") Duration retryDelay) {
}
