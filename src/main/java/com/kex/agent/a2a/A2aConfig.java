// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Clock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentService;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.ui.A2uiProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.info.BuildProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Câblage du client A2A v1.0.1 et du registre d'agents.
 *
 * <p>Aucun bean JDBC n'est déclaré hors du profil {@code shared-memory} (règle de démarrage).
 */
@Configuration(proxyBeanMethods = false)
class A2aConfig {

    private static ObjectMapper a2aObjectMapper() {
        return new ObjectMapper().findAndRegisterModules();
    }

    @Bean
    A2aMetrics a2aMetrics(ObjectProvider<MeterRegistry> meterRegistry) {
        return new A2aMetrics(meterRegistry.getIfAvailable());
    }

    @Bean
    A2aEndpointValidator a2aEndpointValidator(A2aClientProperties properties) {
        return new A2aEndpointValidator(properties);
    }

    @Bean
    A2aClient a2aClient(A2aClientProperties properties,
                        A2aEndpointValidator validator,
                        CircuitBreakerRegistry circuitBreakerRegistry,
                        A2aMetrics metrics) {
        return new A2aHttpClient(properties, validator, circuitBreakerRegistry, a2aObjectMapper(), metrics);
    }

    @Bean
    @Profile("shared-memory")
    A2aAgentRepository jdbcA2aAgentRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcA2aAgentRepository(jdbcTemplate, a2aObjectMapper());
    }

    @Bean
    @ConditionalOnMissingBean(A2aAgentRepository.class)
    A2aAgentRepository encryptedA2aAgentStore(A2aClientProperties properties) {
        return new EncryptedA2aAgentStore(a2aObjectMapper(), properties);
    }

    @Bean
    A2aAgentRegistry a2aAgentRegistry(A2aAgentRepository repository,
                                      A2aClient client,
                                      A2aEndpointValidator validator,
                                      CircuitBreakerRegistry circuitBreakerRegistry) {
        return new A2aAgentRegistry(repository, client, validator, circuitBreakerRegistry,
                a2aObjectMapper(), Clock.systemUTC());
    }

    @Bean
    @Profile("shared-memory")
    A2aDelegationRepository jdbcA2aDelegationRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcA2aDelegationRepository(jdbcTemplate, a2aObjectMapper());
    }

    @Bean
    @ConditionalOnMissingBean(A2aDelegationRepository.class)
    A2aDelegationRepository fileA2aDelegationRepository(A2aClientProperties properties) {
        // Le chemin n'était jamais transmis : hors shared-memory, une délégation, ses réponses et sa
        // clé d'idempotence disparaissaient au redémarrage, alors que la feuille de route les disait
        // persistées sur disque.
        return new FileA2aDelegationRepository(a2aObjectMapper(),
                properties.delegationsPath().isBlank() ? null : java.nio.file.Path.of(properties.delegationsPath()));
    }

    @Bean
    A2aTaskLifecycleService a2aTaskLifecycleService(A2aDelegationRepository repository,
                                                    A2aAgentRegistry registry,
                                                    A2aClientProperties properties,
                                                    SupervisionService supervisionService) {
        return new A2aTaskLifecycleService(repository, registry, properties, supervisionService, Clock.systemUTC());
    }

    @Bean
    A2aMissionOrchestrator a2aMissionOrchestrator(McpToolCatalog mcpToolCatalog,
                                                  A2aAgentRegistry registry,
                                                  A2aTaskLifecycleService lifecycle,
                                                  A2aClientProperties properties,
                                                  SupervisionService supervisionService,
                                                  A2aMetrics metrics) {
        return new A2aMissionOrchestrator(mcpToolCatalog, registry, lifecycle, properties,
                supervisionService, Clock.systemUTC(), metrics);
    }

    @Bean
    @Profile("shared-memory")
    @ConditionalOnProperty(prefix = "kex.a2a.server", name = "enabled", havingValue = "true")
    A2aServerTaskStore jdbcA2aServerTaskStore(JdbcTemplate jdbcTemplate, A2aServerProperties properties) {
        return new JdbcA2aServerTaskStore(jdbcTemplate, a2aObjectMapper(), Clock.systemUTC(),
                properties.maxTasksPerTenant());
    }

    @Bean
    @ConditionalOnProperty(prefix = "kex.a2a.server", name = "enabled", havingValue = "true")
    @ConditionalOnMissingBean(A2aServerTaskStore.class)
    A2aServerTaskStore a2aServerTaskStore(A2aServerProperties properties) {
        return A2aServerTaskStore.inMemory(properties.maxTasksPerTenant());
    }

    @Bean
    @ConditionalOnProperty(prefix = "kex.a2a.server", name = "enabled", havingValue = "true")
    A2aServerService a2aServerService(A2aServerProperties serverProperties,
                                      A2aClientProperties clientProperties,
                                      AgentService agentService,
                                      SupervisionService supervisionService,
                                      A2aServerTaskStore taskStore,
                                      A2aMetrics metrics,
                                      ObjectProvider<BuildProperties> build,
                                      ObjectProvider<A2uiProperties> a2ui) {
        // La carte publie la version de l'agent, pas celle du protocole, que porte son interface.
        String version = build.getIfAvailable() == null ? null : build.getIfAvailable().getVersion();
        A2aServerService server = new A2aServerService(serverProperties, clientProperties, agentService,
                supervisionService, taskStore, Clock.systemUTC(), metrics, version);
        A2uiProperties views = a2ui.getIfAvailable();
        server.views(views != null && views.enabled());
        return server;
    }
}
