// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import com.kex.agent.supervision.CycleLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** Le contrôle périodique des exigences, derrière un {@link CycleLock} comme tout ce qui part seul. */
class RequirementScheduler {

    private static final Logger log = LoggerFactory.getLogger(RequirementScheduler.class);

    private final RequirementService requirements;
    private final CycleLock lock;

    RequirementScheduler(RequirementService requirements, CycleLock lock) {
        this.requirements = requirements;
        this.lock = lock;
    }

    @Scheduled(fixedDelayString = "${kex.agent.argos.prometheus.interval:1m}", initialDelayString = "${kex.agent.argos.prometheus.interval:1m}")
    void tick() {
        if (!lock.acquire()) {
            return;
        }
        try {
            requirements.check();
        } catch (RuntimeException e) {
            log.warn("Contrôle des exigences ARGOS interrompu : {}", e.getMessage());
        } finally {
            lock.release();
        }
    }
}
