// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Clock;
import java.util.concurrent.Executors;

import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.TokenBudgetService;
import com.kex.agent.config.LlmViewService;
import com.kex.agent.mcp.McpToolCatalog;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.architect-mission", name = "enabled", havingValue = "true")
class ArchitectMissionConfig {

    @Bean
    ArchitectMissionService architectMissionService(AgentService agent, McpToolCatalog tools, TokenBudgetService budgets,
                                                    ArchitectMissionProperties properties, LlmViewService llm,
                                                    Clock clock) {
        return new ArchitectMissionService(agent, tools, budgets, properties, () -> llm.describe().model(),
                Executors.newVirtualThreadPerTaskExecutor(), clock);
    }
}
