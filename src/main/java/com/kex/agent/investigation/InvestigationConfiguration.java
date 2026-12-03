// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Le moteur n'existe que si on l'allume. Checkpoints en fichiers sur une instance unique, en base
 * (migration {@code V16}) sous le profil {@code shared-memory}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.investigation", name = "enabled", havingValue = "true")
class InvestigationConfiguration {

    @Bean
    @Profile("!shared-memory")
    InvestigationRepository investigationRepository(ObjectMapper mapper, InvestigationProperties properties) {
        return new FileInvestigationRepository(mapper, Path.of(properties.storePath()));
    }

    @Bean
    @Profile("shared-memory")
    InvestigationRepository sharedInvestigationRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        return new JdbcInvestigationRepository(jdbc, mapper);
    }

    @Bean
    HypothesisEngine hypothesisEngine(InvestigationProperties properties) {
        return new HypothesisEngine(properties.confidenceThreshold());
    }

    @Bean
    InvestigationEngine investigationEngine(InvestigationRepository repository, HypothesisEngine hypotheses,
                                            InvestigationProperties properties) {
        return new InvestigationEngine(repository, hypotheses, properties::budgetFor,
                Set.copyOf(properties.documentaryTools()), Clock.systemUTC());
    }

    @Bean
    SreToolMapping sreToolMapping(InvestigationProperties properties) {
        return properties.mapping();
    }
}
