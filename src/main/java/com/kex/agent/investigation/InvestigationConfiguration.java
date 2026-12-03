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

/**
 * Le moteur n'existe que si on l'allume. Le dépôt JDBC du profil {@code shared-memory} (migration
 * {@code V16}) suivra ; d'ici là, les checkpoints sont des fichiers d'une instance unique.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.investigation", name = "enabled", havingValue = "true")
class InvestigationConfiguration {

    @Bean
    InvestigationRepository investigationRepository(ObjectMapper mapper, InvestigationProperties properties) {
        return new FileInvestigationRepository(mapper, Path.of(properties.storePath()));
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
