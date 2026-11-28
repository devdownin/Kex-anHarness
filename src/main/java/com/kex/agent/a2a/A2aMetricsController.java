// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Exposition opérateur des métriques A2A v1.0.1 (complément de {@code /actuator/prometheus}). */
@RestController
@RequestMapping("/api/agent/a2a/metrics")
public class A2aMetricsController {

    private final A2aMetrics metrics;

    public A2aMetricsController(A2aMetrics metrics) {
        this.metrics = metrics;
    }

    @GetMapping
    public A2aMetrics.Snapshot snapshot() {
        return metrics.snapshot();
    }
}
