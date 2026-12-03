// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentUsage;
import org.springframework.beans.factory.ObjectProvider;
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
    InvestigationRunner investigationRunner(InvestigationEngine engine, ObjectProvider<AgentService> agent, SreToolMapping mapping,
                                            InvestigationProperties properties) {
        Map<String, RiskLevel> risks = properties.risks();
        // Le niveau est lu sur le nom canonique ; les noms exposés de la liste blanche y sont rapprochés.
        ToolNaming naming = new ToolNaming(risks.keySet(), mapping);
        Map<String, RiskLevel> canonical = new LinkedHashMap<>();
        risks.forEach((tool, risk) -> canonical.put(naming.canonical(tool), risk));
        InvestigationRunner.Model model = (owner, conversation, prompt, tools) -> {
            // Résolu à l'appel : le moteur et son API vivent sans modèle, seule la boucle en a besoin.
            AgentAnswer answer = agent.getObject().askReadOnly(owner, conversation, prompt, tools);
            return new InvestigationRunner.Answer(answer.content(), answer.tools(), tokens(answer.usage()));
        };
        return new InvestigationRunner(engine, model, naming, Set.copyOf(properties.readOnlyTools()), canonical,
                properties.maxRounds(), Clock.systemUTC());
    }

    static long tokens(AgentUsage usage) {
        if (usage == null) return 0;
        return (usage.inputTokens() == null ? 0L : usage.inputTokens()) + (usage.outputTokens() == null ? 0L : usage.outputTokens());
    }

    @Bean
    SreToolMapping sreToolMapping(InvestigationProperties properties) {
        return properties.mapping();
    }
}
