// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Sous {@code /api/agent/**} (OPERATOR ou ADMIN), en lecture seule. */
@RestController
@RequestMapping("/api/agent/supervision")
@ConditionalOnProperty(prefix = "kex.agent.argos", name = {"manifests.enabled", "prometheus.enabled"}, havingValue = "true")
class RequirementController {

    private final RequirementService requirements;

    RequirementController(RequirementService requirements) {
        this.requirements = requirements;
    }

    /** Le dernier verdict de chaque exigence mesurée par Prometheus. */
    @GetMapping("/requirements")
    List<RequirementReading> requirements() {
        return requirements.readings();
    }
}
