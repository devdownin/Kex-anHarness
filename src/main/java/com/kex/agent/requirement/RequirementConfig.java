// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.time.Clock;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.investigation.AlertIntake;
import com.kex.agent.manifest.ManifestStore;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.supervision.LocalCycleLock;
import com.kex.agent.supervision.WebhookNotifier;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Câblage du contrôle des exigences : sous les manifestes, dont viennent les contrats, et sous sa propriété. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.argos", name = {"manifests.enabled", "prometheus.enabled"}, havingValue = "true")
@EnableScheduling
class RequirementConfig {

    @Bean
    RequirementService requirementService(ProposalService proposals, ManifestStore manifests,
                                          PrometheusProperties properties, ObjectMapper objectMapper, Clock clock,
                                          ObjectProvider<RequirementAlerts> alerts) {
        RequirementAlerts active = alerts.getIfAvailable();
        return new RequirementService(proposals, manifests, new PrometheusClient(properties.url(), properties.token(),
                properties.timeout(), objectMapper), properties, objectMapper, clock,
                active == null ? UnaryOperator.identity() : active::follow);
    }

    /** Refuse de démarrer sans moteur : une alerte que rien ne suit serait une alerte perdue. */
    @Bean
    @ConditionalOnProperty(prefix = "kex.agent.argos.prometheus.alert", name = "enabled", havingValue = "true")
    RequirementAlerts requirementAlerts(ObjectProvider<AlertIntake> intake, WebhookNotifier notifier,
                                        RequirementAlertProperties properties, PrometheusProperties prometheus) {
        AlertIntake available = intake.getIfAvailable();
        if (available == null) {
            throw new IllegalStateException("kex.agent.argos.prometheus.alert.enabled exige kex.agent.investigation.enabled");
        }
        return new RequirementAlerts(available, notifier::send, properties, prometheus.environment());
    }

    /**
     * Un verrou local, même à plusieurs répliques : le contrôle ne fait que lire, et ses verdicts restent
     * en mémoire. Un verrou partagé laisserait vides les répliques qui ne l'obtiennent pas.
     */
    @Bean
    RequirementScheduler requirementScheduler(RequirementService requirements) {
        return new RequirementScheduler(requirements, new LocalCycleLock());
    }

    @Bean
    MeterBinder argosRequirementMetrics(RequirementService requirements) {
        return registry -> {
            for (RequirementReading.Status status : RequirementReading.Status.values()) {
                Gauge.builder("kex.argos.requirements", requirements,
                                s -> s.readings().stream().filter(r -> r.status() == status).count())
                        .description("Exigences mesurées par Prometheus, par verdict du dernier contrôle")
                        .tag("status", status.name())
                        .register(registry);
            }
        };
    }
}
