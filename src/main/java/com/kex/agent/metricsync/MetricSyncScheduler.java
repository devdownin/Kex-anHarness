// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import com.kex.agent.supervision.CycleLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Le départ autonome de la réconciliation, derrière un {@link CycleLock} à son nom : deux répliques
 * n'appliquent pas la même proposition ensemble, et le cycle de supervision ne l'attend jamais.
 */
class MetricSyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(MetricSyncScheduler.class);

    private final MetricSyncService sync;
    private final CycleLock lock;

    MetricSyncScheduler(MetricSyncService sync, CycleLock lock) {
        this.sync = sync;
        this.lock = lock;
    }

    @Scheduled(fixedDelayString = "${kex.agent.argos.sync.interval:5m}", initialDelayString = "${kex.agent.argos.sync.interval:5m}")
    void tick() {
        if (!lock.acquire()) {
            return;
        }
        try {
            sync.runCycle();
        } catch (RuntimeException e) {
            log.warn("Cycle de réconciliation ARGOS interrompu : {}", e.getMessage());
        } finally {
            lock.release();
        }
    }
}
