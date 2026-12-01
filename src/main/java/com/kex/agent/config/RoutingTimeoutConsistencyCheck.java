// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Une route dont les délais cumulés dépassent {@code kex.agent.request-timeout} ne peut pas basculer
 * jusqu'au bout. Un avertissement au démarrage, pas un échec : même posture que
 * {@code AutomationTimeoutConsistencyCheck}, et la vue Modèle le répète
 * ({@link LlmViewService}).
 */
@Component
@ConditionalOnProperty(prefix = "kex.models", name = "enabled", havingValue = "true")
class RoutingTimeoutConsistencyCheck {

    private static final Logger log = LoggerFactory.getLogger(RoutingTimeoutConsistencyCheck.class);

    private final LlmRoutingProperties routing;
    private final AgentProperties agent;

    RoutingTimeoutConsistencyCheck(LlmRoutingProperties routing, AgentProperties agent) {
        this.routing = routing;
        this.agent = agent;
    }

    @EventListener(ApplicationReadyEvent.class)
    void check() {
        List<String> slow = routing.routesBeyond(agent.requestTimeout());
        if (!slow.isEmpty()) {
            log.warn("Routes de modèle plus longues que kex.agent.request-timeout ({}) : {}. La dernière "
                    + "destination de secours serait coupée avant de répondre ; réduire les délais par "
                    + "destination (kex.models.endpoints.*.timeout) ou allonger le plafond de l'échange",
                    agent.requestTimeout(), String.join(", ", slow));
        }
    }
}
