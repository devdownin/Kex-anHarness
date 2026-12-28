// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.security.Principal;
import java.util.List;

import com.kex.agent.config.ActorIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Déclenchement manuel d'une passe de pré-investigation sur les dépassements prédits {@code ACTIVE}. */
@RestController
@RequestMapping("/api/agent/forecasts/breaches/pre-investigate")
@ConditionalOnBean(ForecastPreInvestigationService.class)
class ForecastPreInvestigationController {

    private final ForecastPreInvestigationService service;

    ForecastPreInvestigationController(ForecastPreInvestigationService service) {
        this.service = service;
    }

    @PostMapping
    List<ForecastPreInvestigationService.TriggeredBreach> trigger(Principal principal) {
        return service.checkNow(ActorIdentity.tenantOf(principal));
    }
}
