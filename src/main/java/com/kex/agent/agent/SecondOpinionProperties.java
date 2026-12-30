// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.time.Duration;

import jakarta.validation.constraints.Min;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Le second avis qu'une personne demande sur une réponse du chat. Jamais automatique : l'appel ne part
 * qu'au clic, et compte dans le budget de jetons et la limite de débit de l'appelant.
 */
@ConfigurationProperties("kex.agent.second-opinion")
@Validated
public record SecondOpinionProperties(
        /** Faux : ni route, ni bouton dans la console. */
        @DefaultValue("true") boolean enabled,
        /** Au-delà, l'absence d'avis est dite plutôt qu'attendue. */
        @DefaultValue("60s") @DurationMin(seconds = 1) Duration timeout,
        /** Plafond de l'avis lui-même. */
        @DefaultValue("1500") @Min(200) int maxTokens,
        /** Ce qui est relu de la réponse. */
        @DefaultValue("12000") @Min(200) int maxAnswerCharacters,
        /** Ce qui est relu des résultats d'outils, tous outils confondus. */
        @DefaultValue("24000") @Min(0) int maxEvidenceCharacters) {
}
