// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.nio.file.Path;
import java.time.Clock;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
                                    ObjectMapper objectMapper, Clock clock) {
        return new ProposalService(repository, properties, objectMapper, clock);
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
