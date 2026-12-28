// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Clock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.LocalCycleLock;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Câblage du suivi de fraîcheur documentaire Argos RAG : actif uniquement si les manifestes sont
 * montés et si {@code kex.argos.doc-freshness.enabled=true}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.argos.doc-freshness", name = "enabled", havingValue = "true")
@ConditionalOnBean(ManifestStore.class)
@EnableScheduling
class DocFreshnessConfig {

    @Bean
    DocFreshnessService docFreshnessService(ManifestStore manifests, DocFreshnessProperties properties,
                                            ObjectMapper objectMapper, Clock clock) {
        return new DocFreshnessService(manifests, new DocFreshnessClient(properties, objectMapper), clock);
    }

    @Bean
    DocFreshnessScheduler docFreshnessScheduler(DocFreshnessService service) {
        return new DocFreshnessScheduler(service, new LocalCycleLock());
    }

    @Bean
    MeterBinder argosDocFreshnessMetrics(DocFreshnessService service) {
        return registry -> {
            for (DocFreshnessReading.Status status : DocFreshnessReading.Status.values()) {
                Gauge.builder("kex.argos.doc.freshness.components", service,
                                s -> s.readings().stream().filter(r -> r.status() == status).count())
                        .description("Composants supervisés par état de fraîcheur documentaire dans Argos RAG")
                        .tag("status", status.name())
                        .register(registry);
            }
        };
    }
}
