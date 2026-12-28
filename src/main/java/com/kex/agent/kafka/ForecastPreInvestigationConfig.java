// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.time.Clock;

import com.kex.agent.investigation.InvestigationEngine;
import com.kex.agent.supervision.LocalCycleLock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Câblage opt-in de la pré-investigation sur prévisions Argos Explorer : actif uniquement si le
 * moteur d'investigation est monté et {@code kex.agent.forecasts.pre-investigation.enabled=true}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.forecasts.pre-investigation", name = "enabled", havingValue = "true")
@ConditionalOnBean(InvestigationEngine.class)
@EnableScheduling
class ForecastPreInvestigationConfig {

    @Bean
    ForecastPreInvestigationService forecastPreInvestigationService(
            ForecastViewService forecasts, InvestigationEngine engine,
            ForecastPreInvestigationProperties properties, Clock clock) {
        return new ForecastPreInvestigationService(forecasts, engine, properties, clock);
    }

    @Bean
    ForecastPreInvestigationScheduler forecastPreInvestigationScheduler(ForecastPreInvestigationService service) {
        return new ForecastPreInvestigationScheduler(service, new LocalCycleLock());
    }
}
