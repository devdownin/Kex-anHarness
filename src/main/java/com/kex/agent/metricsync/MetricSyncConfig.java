// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.config.ClientCredentialsTokenSource;
import com.kex.agent.manifest.ManifestStore;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.supervision.CycleLock;
import com.kex.agent.supervision.JdbcCycleLock;
import com.kex.agent.supervision.LocalCycleLock;
import com.kex.agent.supervision.SupervisionService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Câblage de la réconciliation vers Explorer (et, en opt-in, vers la supervision des processus
 * d'Argos Supervisor) : sous les manifestes (les propositions en dépendent) et sous sa propre
 * propriété, puisqu'elle écrit dans la configuration de supervision.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.argos", name = {"manifests.enabled", "sync.enabled"}, havingValue = "true")
@EnableScheduling
class MetricSyncConfig {

    static final String LOCK_NAME = "argos-metric-sync";

    @Bean
    MetricSyncService metricSyncService(ProposalService proposals, ManifestStore manifests,
                                        MetricSyncProperties properties, ObjectMapper objectMapper, Clock clock,
                                        ObjectProvider<SupervisionService> supervision,
                                        ObjectProvider<MeterRegistry> meters) {
        java.util.function.Supplier<String> token = properties.clientCredentials() == null
                ? properties::token
                : new ClientCredentialsTokenSource(properties.clientCredentials(),
                        java.net.http.HttpClient.newBuilder().connectTimeout(properties.timeout()).build(),
                        objectMapper, clock);
        return new MetricSyncService(proposals, manifests, new ExplorerMetricsClient(properties.explorerUrl(),
                token, properties.timeout(), objectMapper), properties, objectMapper, clock,
                supervision == null ? null : supervision.getIfAvailable(),
                meters == null ? null : meters.getIfAvailable());
    }

    /**
     * La dérive et les processus gérés en indicateurs Prometheus (A2.9) : composants par statut,
     * âge du plus ancien contrôle, et nombre de processus supervisés issus de manifestes ARGOS.
     * {@code UNKNOWN} reste un statut à part, et un âge sans contrôle vaut {@code NaN}, jamais zéro.
     */
    MeterBinder argosDriftMetrics(MetricSyncService sync, Clock clock) {
        return argosDriftMetrics(sync, null, clock);
    }

    @Bean
    MeterBinder argosDriftMetrics(MetricSyncService sync, ObjectProvider<SupervisionService> supervision, Clock clock) {
        return registry -> {
            for (MetricSyncService.DriftStatus status : MetricSyncService.DriftStatus.values()) {
                Gauge.builder("kex.argos.drift.components", sync,
                                s -> s.drift().stream().filter(r -> r.status() == status).count())
                        .description("Composants par statut de dérive de leur configuration (Explorer et processus Supervisor)")
                        .tag("status", status.name())
                        .register(registry);
            }
            Gauge.builder("kex.argos.drift.check.age", sync, s -> s.drift().stream()
                            .map(MetricSyncService.DriftReport::checkedAt).min(Instant::compareTo)
                            .map(oldest -> Math.max(0, Duration.between(oldest, clock.instant()).toMillis()) / 1000d)
                            .orElse(Double.NaN))
                    .description("Âge du plus ancien contrôle de dérive ; NaN sans contrôle")
                    .baseUnit("seconds")
                    .register(registry);
            SupervisionService sup = supervision == null ? null : supervision.getIfAvailable();
            if (sup != null) {
                Gauge.builder("kex.argos.managed.processes", sup,
                                s -> s.processes().stream()
                                        .filter(p -> p.observation() != null && p.observation().componentId() != null)
                                        .count())
                        .description("Processus supervisés dans Argos Supervisor gérés par un manifeste ARGOS")
                        .register(registry);
            }
        };
    }

    @Bean
    MetricSyncScheduler metricSyncScheduler(MetricSyncService sync, MetricSyncProperties properties,
                                            ObjectProvider<JdbcTemplate> jdbc, Clock clock) {
        JdbcTemplate jdbcTemplate = jdbc.getIfAvailable();
        CycleLock lock = jdbcTemplate == null ? new LocalCycleLock()
                : new JdbcCycleLock(LOCK_NAME, jdbcTemplate, clock, properties.lockAtMostFor());
        return new MetricSyncScheduler(sync, lock);
    }
}
