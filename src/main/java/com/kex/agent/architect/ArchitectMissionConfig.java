// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Clock;
import java.util.concurrent.Executors;

import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.SurfaceComposer;
import com.kex.agent.agent.TokenBudgetService;
import com.kex.agent.config.LlmViewService;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.supervision.SupervisionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.architect-mission", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ArchitectDiffAlertProperties.class)
class ArchitectMissionConfig {

    @Bean
    ArchitectDiffAlertService architectDiffAlertService(McpToolCatalog tools, ArchitectMissionProperties properties,
                                                        ArchitectDiffAlertProperties alertProperties,
                                                        ObjectProvider<SurfaceComposer> surfaceComposer) {
        return new ArchitectDiffAlertService(tools, properties, alertProperties, surfaceComposer.getIfAvailable());
    }

    @Bean
    ArchitectMissionService architectMissionService(AgentService agent, McpToolCatalog tools, TokenBudgetService budgets,
                                                    ArchitectMissionProperties properties, LlmViewService llm,
                                                    Clock clock, ArchitectDiffAlertService diffAlerts) {
        return new ArchitectMissionService(agent, tools, budgets, properties, () -> llm.describe().model(),
                Executors.newVirtualThreadPerTaskExecutor(), clock, diffAlerts);
    }

    @Bean
    OntologyArbitrationService ontologyArbitrationService(AgentService agent, McpToolCatalog tools,
                                                          TokenBudgetService budgets,
                                                          ArchitectMissionProperties properties, LlmViewService llm,
                                                          ObjectProvider<SurfaceComposer> surfaceComposer,
                                                          ObjectProvider<SupervisionService> supervision,
                                                          @Value("${kex.agent.kafka.connection:kafka-explorer}") String kafkaConnection) {
        return new OntologyArbitrationService(agent, tools, budgets, properties, () -> llm.describe().model(),
                surfaceComposer.getIfAvailable(), kafkaConnection, supervision.getIfAvailable());
    }
}
