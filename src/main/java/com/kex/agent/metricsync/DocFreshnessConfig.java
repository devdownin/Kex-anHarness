// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.ManifestStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Câblage du contrôle de fraîcheur documentaire Argos RAG ({@code FRESH}/{@code STALE}/{@code MISSING}) :
 * actif par défaut dès que les manifestes ARGOS sont allumés, silencieux si {@code rag-url} est vide.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("'${kex.agent.argos.manifests.enabled:false}' == 'true' and '${kex.agent.argos.doc-freshness.enabled:true}' == 'true'")
@EnableScheduling
class DocFreshnessConfig {

    @Bean
    DocFreshnessService docFreshnessService(ManifestStore manifests, DocFreshnessProperties properties,
                                            ObjectMapper mapper, Clock clock) {
        return new DocFreshnessService(manifests, properties, mapper, clock);
    }

    @Bean
    MeterBinder argosDocFreshnessMetrics(DocFreshnessService freshness, Clock clock) {
        return registry -> {
            for (DocFreshnessService.FreshnessStatus status : DocFreshnessService.FreshnessStatus.values()) {
                Gauge.builder("kex.argos.doc.freshness.components", freshness,
                                s -> s.reports().stream().filter(r -> r.status() == status).count())
                        .description("Composants ARGOS par état de fraîcheur de leur documentation dans Argos RAG")
                        .tag("status", status.name())
                        .register(registry);
            }
            Gauge.builder("kex.argos.doc.freshness.check.age", freshness, s -> s.reports().stream()
                            .map(DocFreshnessService.ComponentFreshness::checkedAt).min(Instant::compareTo)
                            .map(oldest -> Math.max(0, Duration.between(oldest, clock.instant()).toMillis()) / 1000d)
                            .orElse(Double.NaN))
                    .description("Âge du plus ancien contrôle de fraîcheur documentaire ; NaN sans contrôle")
                    .baseUnit("seconds")
                    .register(registry);
        };
    }

    @Bean
    DocFreshnessScheduler docFreshnessScheduler(DocFreshnessService freshness) {
        return new DocFreshnessScheduler(freshness);
    }

    static class DocFreshnessScheduler {

        private final DocFreshnessService freshness;

        DocFreshnessScheduler(DocFreshnessService freshness) {
            this.freshness = freshness;
        }

        @Scheduled(fixedDelayString = "${kex.agent.argos.doc-freshness.interval:5m}", initialDelayString = "30s")
        void run() {
            freshness.check();
        }
    }
}
