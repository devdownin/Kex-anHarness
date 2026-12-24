// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * La lecture de l'événement « manifeste publié ». Le type de l'erreur seulement : le message d'une
 * exception de base ou de broker porte des adresses, et {@code /actuator/health} est ouvert.
 */
class ManifestEventsHealthIndicator implements HealthIndicator {

    private final ManifestEventListener listener;

    ManifestEventsHealthIndicator(ManifestEventListener listener) {
        this.listener = listener;
    }

    @Override
    public Health health() {
        String failure = listener.lastFailure();
        if (failure != null) {
            return Health.down().withDetail("reason", "lecture interrompue, reprise automatique en cours")
                    .withDetail("error", failure).build();
        }
        return listener.isRunning() ? Health.up().build()
                : Health.down().withDetail("reason", "consommateur arrêté").build();
    }
}
