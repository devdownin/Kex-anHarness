// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Pré-investigation proactive en lecture seule à partir des dépassements de seuils prédits
 * ({@code visibility=ACTIVE}) publiés par Argos Explorer. Éteint par défaut.
 *
 * @param enabled  active la sonde périodique et le déclenchement manuel
 * @param interval période entre deux relevés des dépassements prédits
 * @param tenant   locataire dans lequel les pré-investigations sont ouvertes
 */
@ConfigurationProperties("kex.agent.forecasts.pre-investigation")
public record ForecastPreInvestigationProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("5m") Duration interval,
        @DefaultValue("default") String tenant) {
}
