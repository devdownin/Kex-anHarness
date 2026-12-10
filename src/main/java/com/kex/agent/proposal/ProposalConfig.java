// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.nio.file.Path;
import java.time.Clock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.ManifestStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/** Sous la propriété des manifestes ; fichiers par défaut, base sous {@code shared-memory}. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.argos.manifests", name = "enabled", havingValue = "true")
class ProposalConfig {

    @Bean
    @ConditionalOnMissingBean(ProposalRepository.class)
    ProposalRepository fileProposalRepository(ObjectMapper objectMapper, ProposalProperties properties) {
        return new FileProposalRepository(objectMapper, Path.of(properties.storePath()));
    }

    @Bean
    ProposalService proposalService(ProposalRepository repository, ProposalProperties properties,
                                    ObjectMapper objectMapper, Clock clock, ApplicationEventPublisher events) {
        return new ProposalService(repository, properties, objectMapper, clock, events);
    }

    /**
     * Le registre de l'actuator quand il est là ; un {@code @ConditionalOnBean} serait évalué avant
     * l'autoconfiguration qui le crée, et les indicateurs disparaîtraient sans bruit.
     */
    @Bean
    ArgosMetrics argosMetrics(ObjectProvider<MeterRegistry> registry, ManifestStore manifests,
                              ProposalService proposals, Clock clock) {
        return new ArgosMetrics(registry.getIfAvailable(SimpleMeterRegistry::new), manifests, proposals, clock);
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("shared-memory")
    static class JdbcProposalConfig {

        @Bean
        ProposalRepository jdbcProposalRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
            return new JdbcProposalRepository(jdbcTemplate, objectMapper);
        }
    }
}
