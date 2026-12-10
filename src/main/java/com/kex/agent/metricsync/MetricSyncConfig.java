// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.time.Clock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.ManifestStore;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.supervision.CycleLock;
import com.kex.agent.supervision.JdbcCycleLock;
import com.kex.agent.supervision.LocalCycleLock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Câblage de la réconciliation vers Explorer : sous les manifestes (les propositions en dépendent)
 * et sous sa propre propriété, puisqu'elle écrit dans un autre système.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.argos", name = {"manifests.enabled", "sync.enabled"}, havingValue = "true")
@EnableScheduling
class MetricSyncConfig {

    static final String LOCK_NAME = "argos-metric-sync";

    @Bean
    MetricSyncService metricSyncService(ProposalService proposals, ManifestStore manifests,
                                        MetricSyncProperties properties, ObjectMapper objectMapper, Clock clock) {
        return new MetricSyncService(proposals, manifests, new ExplorerMetricsClient(properties.explorerUrl(),
                properties.token(), properties.timeout(), objectMapper), properties, objectMapper, clock);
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
