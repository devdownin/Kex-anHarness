// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import com.kex.agent.supervision.CycleLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** Sonde périodique des dépassements prédits, gardée par un {@link CycleLock}. */
class ForecastPreInvestigationScheduler {

    private static final Logger log = LoggerFactory.getLogger(ForecastPreInvestigationScheduler.class);

    private final ForecastPreInvestigationService service;
    private final CycleLock lock;

    ForecastPreInvestigationScheduler(ForecastPreInvestigationService service, CycleLock lock) {
        this.service = service;
        this.lock = lock;
    }

    @Scheduled(fixedDelayString = "${kex.agent.forecasts.pre-investigation.interval:5m}",
            initialDelayString = "${kex.agent.forecasts.pre-investigation.interval:5m}")
    void tick() {
        if (!lock.acquire()) {
            return;
        }
        try {
            service.checkNow();
        } catch (RuntimeException e) {
            log.warn("Pré-investigation sur prévisions interrompue : {}", e.getMessage());
        } finally {
            lock.release();
        }
    }
}
