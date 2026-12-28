// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import com.kex.agent.supervision.CycleLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** Contrôle périodique de la fraîcheur documentaire, gardé par un {@link CycleLock}. */
class DocFreshnessScheduler {

    private static final Logger log = LoggerFactory.getLogger(DocFreshnessScheduler.class);

    private final DocFreshnessService service;
    private final CycleLock lock;

    DocFreshnessScheduler(DocFreshnessService service, CycleLock lock) {
        this.service = service;
        this.lock = lock;
    }

    @Scheduled(fixedDelayString = "${kex.argos.doc-freshness.interval:2m}",
            initialDelayString = "${kex.argos.doc-freshness.interval:2m}")
    void tick() {
        if (!lock.acquire()) {
            return;
        }
        try {
            service.check();
        } catch (RuntimeException e) {
            log.warn("Contrôle de fraîcheur documentaire interrompu : {}", e.getMessage());
        } finally {
            lock.release();
        }
    }
}
