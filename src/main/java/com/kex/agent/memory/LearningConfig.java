// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentService;
import com.kex.agent.config.AgentProperties;
import com.kex.agent.config.LlmRoutingProperties;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.skills.CharterService;
import com.kex.agent.skills.McpSkillImporter;
import com.kex.agent.skills.RefusalSkillProposer;
import com.kex.agent.skills.SkillCurator;
import com.kex.agent.skills.SkillProbeService;
import com.kex.agent.skills.SkillsService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.memory", name = "enabled", havingValue = "true", matchIfMissing = true)
class LearningConfig {
    @Bean
    @Profile("!shared-memory")
    LearningRepository fileLearningRepository(ObjectMapper mapper, MemoryProperties properties,
            @Value("${kex.agent.memory.storage-directory:${user.home}/.kex/memory}") String directory) {
        return new FileLearningRepository(mapper, Path.of(directory, "learning.json"), properties.capacity());
    }

    @Bean
    @Profile("shared-memory")
    LearningRepository jdbcLearningRepository(JdbcTemplate jdbc, MemoryProperties properties) {
        return new JdbcLearningRepository(jdbc, properties.capacity());
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(LearningConfig.class);

    @Bean
    SkillsService skillsService(LearningRepository repository, Clock clock,
                                ObjectProvider<com.kex.agent.investigation.RagFeedbackExporter> ragFeedback) {
        SkillsService service = new SkillsService(repository, clock);
        com.kex.agent.investigation.RagFeedbackExporter exporter = ragFeedback == null ? null : ragFeedback.getIfAvailable();
        if (exporter != null) {
            service.onApproved(entry -> {
                try {
                    exporter.exportRunbook(entry);
                } catch (RuntimeException ex) {
                    log.warn("Export runbook Argos RAG ignoré pour {} : {}", entry.id(), ex.getMessage());
                }
            });
            service.onRetired(id -> {
                try {
                    exporter.removeRunbook(id);
                } catch (RuntimeException ex) {
                    log.warn("Suppression runbook Argos RAG ignorée pour {} : {}", id, ex.getMessage());
                }
            });
        }
        return service;
    }

    @Bean
    SkillCurator skillCurator(SkillsService skills, LongTermMemoryService memory, AgentProperties agent,
                              MemoryProperties properties, Clock clock,
                              ObjectProvider<LlmRoutingProperties> routingProvider,
                              @Value("${spring.ai.openai.chat.options.model:${spring.ai.anthropic.chat.options.model:}}") String model) {
        String activeModel = resolveActiveModel(routingProvider.getIfAvailable(), model);
        return new SkillCurator(skills, memory, agent.systemPrompt(), properties, clock, activeModel);
    }

    @Bean
    SkillProbeService skillProbeService(SkillsService skills, AgentService agent, MemoryProperties properties,
                                        Clock clock,
                                        ObjectProvider<LlmRoutingProperties> routingProvider,
                                        @Value("${spring.ai.model.chat:anthropic}") String provider,
                                        @Value("${spring.ai.openai.chat.options.model:${spring.ai.anthropic.chat.options.model:}}") String model) {
        LlmRoutingProperties routing = routingProvider.getIfAvailable();
        String activeProvider = resolveActiveProvider(routing, provider);
        String activeModel = resolveActiveModel(routing, model);
        return new SkillProbeService(skills, agent, properties.skills(), clock, activeProvider, activeModel);
    }

    static String resolveActiveModel(LlmRoutingProperties routing, String fallbackModel) {
        LlmRoutingProperties.Endpoint primary = primaryEndpoint(routing);
        if (primary != null && primary.model() != null && !primary.model().isBlank()) {
            return primary.model();
        }
        return fallbackModel;
    }

    static String resolveActiveProvider(LlmRoutingProperties routing, String fallbackProvider) {
        LlmRoutingProperties.Endpoint primary = primaryEndpoint(routing);
        if (primary != null && primary.provider() != null) {
            return primary.provider().name().toLowerCase(Locale.ROOT);
        }
        return fallbackProvider;
    }

    private static LlmRoutingProperties.Endpoint primaryEndpoint(LlmRoutingProperties routing) {
        if (routing == null || !routing.enabled()) {
            return null;
        }
        List<String> route = routing.routes().getOrDefault(LlmRoutingProperties.Task.CHAT, List.of());
        for (String endpointId : route) {
            LlmRoutingProperties.Endpoint endpoint = routing.endpoints().get(endpointId);
            if (endpoint != null) {
                return endpoint;
            }
        }
        return null;
    }

    /** Sans mémoire activée, personne n'écoute l'événement : les refus ne font que durcir le plancher. */
    @Bean
    RefusalSkillProposer refusalSkillProposer(SkillsService skills) {
        return new RefusalSkillProposer(skills);
    }

    @Bean
    McpSkillImporter mcpSkillImporter(McpToolCatalog catalog, SkillsService skills, ObjectMapper mapper, Clock clock,
                                      org.springframework.beans.factory.ObjectProvider<com.kex.agent.mcp.McpSkillsExtensionClient> extension) {
        return new McpSkillImporter(catalog, skills, mapper, clock, extension.getIfAvailable());
    }

    @Bean
    CharterService charterService(LearningRepository repository, Clock clock) {
        return new CharterService(repository, clock);
    }

    @Bean
    LongTermMemoryService longTermMemoryService(LearningRepository repository, SkillsService skills,
                                                CharterService charter, MemoryProperties properties,
                                                Clock clock,
                                                ObjectProvider<com.kex.agent.tools.ToolOutputScrubber> scrubber) {
        return new LongTermMemoryService(repository, skills, charter, properties, clock, scrubber.getIfAvailable());
    }
}
