// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.time.Clock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.ManifestService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/** Sous la même propriété que la réception : sans manifestes, il n'y a rien à assembler. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.argos.manifests", name = "enabled", havingValue = "true")
class ArchitectureConfig {

    /** Assez pour suivre une journée de merges ; les plus anciens sortent. */
    static final int IN_MEMORY_CAPACITY = 100;

    @Bean
    @ConditionalOnMissingBean(ArchitectureSnapshotStore.class)
    ArchitectureSnapshotStore inMemoryArchitectureSnapshotStore() {
        return new InMemoryArchitectureSnapshotStore(IN_MEMORY_CAPACITY);
    }

    @Bean
    ArchitectureReconciliation architectureReconciliation(ManifestService manifests, ArchitectureSnapshotStore store,
                                                          ObjectMapper objectMapper, Clock clock,
                                                          ApplicationEventPublisher events) {
        return new ArchitectureReconciliation(manifests, store, objectMapper, clock, events);
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("shared-memory")
    static class JdbcArchitectureConfig {

        @Bean
        ArchitectureSnapshotStore jdbcArchitectureSnapshotStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
            return new JdbcArchitectureSnapshotStore(jdbcTemplate, objectMapper);
        }
    }
}
