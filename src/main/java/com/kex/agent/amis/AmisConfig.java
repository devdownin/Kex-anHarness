// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Câblage Spring du module AMIS (ADR-AMIS-01), entièrement conditionné à
 * {@code kex.agent.amis.enabled=true}. Stockage en mémoire par défaut ; bascule sur
 * {@link JdbcAmisStore} sous le profil {@code shared-memory} (aucun starter JDBC requis hors profil).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.amis", name = "enabled", havingValue = "true")
public class AmisConfig {

    @Bean
    @ConditionalOnMissingBean(AmisStore.class)
    AmisStore inMemoryAmisStore() {
        return new InMemoryAmisStore();
    }

    @Bean
    AmisEndpointValidator amisEndpointValidator(AmisProperties properties) {
        return new AmisEndpointValidator(properties);
    }

    @Bean
    AmisSecretStore amisSecretStore(AmisProperties properties, ObjectProvider<Clock> clock) {
        return new AmisSecretStore(properties, clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    AmisMetrics amisMetrics(ObjectProvider<MeterRegistry> meters) {
        return new AmisMetrics(meters.getIfAvailable());
    }

    @Bean
    AmisAuditService amisAuditService(AmisStore store, ObjectProvider<Clock> clock) {
        return new AmisAuditService(store, clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    SourceRegistryService sourceRegistryService(AmisStore store, AmisEndpointValidator validator,
                                                AmisSecretStore secretStore, AmisAuditService audit,
                                                AmisMetrics metrics, AmisProperties properties,
                                                ObjectProvider<Clock> clock) {
        return new SourceRegistryService(store, validator, secretStore, audit, metrics, properties,
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    ParserRegistry amisParserRegistry() {
        return new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser()));
    }

    @Bean
    CanonicalNormalizer canonicalNormalizer(AmisProperties properties,
                                            ObjectProvider<ToolOutputScrubber> scrubber) {
        return new CanonicalNormalizer(properties, scrubber.getIfAvailable(ToolOutputScrubber::new));
    }

    @Bean
    AlertLifecycleService alertLifecycleService(AmisStore store, ParserRegistry parserRegistry,
                                                CanonicalNormalizer normalizer,
                                                SourceRegistryService sourceRegistry,
                                                AmisAuditService audit, AmisMetrics metrics,
                                                ObjectProvider<Clock> clock) {
        return new AlertLifecycleService(store, parserRegistry, normalizer, sourceRegistry, audit, metrics,
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    WebhookIngestionService webhookIngestionService(AmisStore store, AmisSecretStore secretStore,
                                                    SourceRegistryService sourceRegistry,
                                                    AlertLifecycleService lifecycle,
                                                    AmisAuditService audit, AmisMetrics metrics,
                                                    ObjectProvider<ToolOutputScrubber> scrubber,
                                                    AmisProperties properties, ObjectMapper objectMapper,
                                                    ObjectProvider<Clock> clock) {
        return new WebhookIngestionService(store, secretStore, sourceRegistry, lifecycle, audit, metrics,
                scrubber.getIfAvailable(ToolOutputScrubber::new), properties, objectMapper,
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("shared-memory")
    static class JdbcAmisConfig {

        @Bean
        AmisStore jdbcAmisStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
            return new JdbcAmisStore(jdbcTemplate, objectMapper);
        }
    }
}
