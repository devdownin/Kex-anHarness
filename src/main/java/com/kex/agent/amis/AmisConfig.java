// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.investigation.AlertIntake;
import com.kex.agent.supervision.CycleLock;
import com.kex.agent.supervision.JdbcCycleLock;
import com.kex.agent.supervision.LocalCycleLock;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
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
    DeclarativeParserService declarativeParserService(AmisStore store, AmisAuditService audit,
                                                      AmisMetrics metrics, ObjectProvider<Clock> clock) {
        return new DeclarativeParserService(store, audit, metrics, clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    AmisUnknownFormatProposer amisUnknownFormatProposer(AmisStore store, AmisSecretStore secretStore,
                                                        DeclarativeParserService declarativeParsers,
                                                        AmisAuditService audit,
                                                        ObjectProvider<ToolOutputScrubber> scrubber,
                                                        ObjectMapper objectMapper) {
        return new AmisUnknownFormatProposer(store, secretStore, declarativeParsers, audit,
                scrubber.getIfAvailable(ToolOutputScrubber::new), objectMapper);
    }

    @Bean
    @Primary
    AmisAlertIntakeBridge amisAlertIntakeBridge(
            ObjectProvider<AlertIntake> alertIntake,
            AmisStore store,
            ObjectMapper objectMapper,
            ObjectProvider<KafkaAlertEventPublisher> kafkaDelegate,
            @Value("${kex.agent.amis.intake.auto-run:false}") boolean autoRun,
            @Value("${kex.agent.amis.intake.open-on-replay:false}") boolean openOnReplay) {
        return new AmisAlertIntakeBridge(alertIntake, store, objectMapper, kafkaDelegate.getIfAvailable(),
                autoRun, AmisAlertIntakeBridge.DEFAULT_COOLDOWN, openOnReplay);
    }

    @Bean
    AmisOutboxService amisOutboxService(AmisStore store, AlertEventPublisher publisher,
                                        ObjectMapper objectMapper, AmisMetrics metrics,
                                        ObjectProvider<Clock> clock) {
        return new AmisOutboxService(store, publisher, objectMapper, metrics,
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    AlertLifecycleService alertLifecycleService(AmisStore store, ParserRegistry parserRegistry,
                                                CanonicalNormalizer normalizer,
                                                SourceRegistryService sourceRegistry,
                                                AmisAuditService audit, AmisMetrics metrics,
                                                DeclarativeParserService declarativeParsers,
                                                AmisOutboxService outboxService,
                                                ObjectProvider<Clock> clock) {
        return new AlertLifecycleService(store, parserRegistry, normalizer, sourceRegistry, audit, metrics,
                clock.getIfAvailable(Clock::systemUTC), declarativeParsers, outboxService);
    }

    @Bean
    AmisReplayService amisReplayService(AmisStore store, ParserRegistry parserRegistry,
                                        DeclarativeParserService declarativeParsers,
                                        CanonicalNormalizer normalizer, AlertLifecycleService lifecycle,
                                        AmisSecretStore secretStore, AmisAuditService audit,
                                        AmisMetrics metrics, ObjectMapper objectMapper,
                                        ObjectProvider<Clock> clock) {
        return new AmisReplayService(store, parserRegistry, declarativeParsers, normalizer, lifecycle,
                secretStore, audit, metrics, objectMapper, clock.getIfAvailable(Clock::systemUTC));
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

    @Bean
    PromqlGuard promqlGuard() {
        return new PromqlGuard();
    }

    @Bean
    AmisPrometheusClient amisPrometheusClient(AmisEndpointValidator validator, ObjectMapper objectMapper,
                                              AmisMetrics metrics, ObjectProvider<Clock> clock) {
        return new AmisPrometheusClient(validator, objectMapper, metrics,
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    AlertmanagerApiClient alertmanagerApiClient(AmisEndpointValidator validator, ObjectMapper objectMapper) {
        return new AlertmanagerApiClient(validator, objectMapper);
    }

    @Bean(name = "amisReconcileLock")
    @Profile("!shared-memory")
    CycleLock localAmisReconcileLock() {
        return new LocalCycleLock();
    }

    @Bean
    PushPullReconciler pushPullReconciler(AmisStore store, AmisPrometheusClient prometheusClient,
                                          AlertmanagerApiClient alertmanagerApiClient,
                                          CanonicalNormalizer normalizer, AlertLifecycleService lifecycle,
                                          SourceRegistryService sourceRegistry, AmisMetrics metrics,
                                          @Qualifier("amisReconcileLock") CycleLock reconcileLock,
                                          ObjectProvider<Clock> clock) {
        return new PushPullReconciler(store, prometheusClient, alertmanagerApiClient, normalizer, lifecycle,
                sourceRegistry, metrics, reconcileLock, clock.getIfAvailable(Clock::systemUTC),
                PushPullReconciler.DEFAULT_GRACE_WINDOW);
    }

    @Bean
    AmisRequirementFacade amisRequirementFacade(AmisStore store, PromqlGuard promqlGuard,
                                                AmisPrometheusClient prometheusClient,
                                                ObjectProvider<Clock> clock) {
        return new AmisRequirementFacade(store, promqlGuard, prometheusClient,
                clock.getIfAvailable(Clock::systemUTC));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "kex.agent.amis.kafka", name = "enabled", havingValue = "true")
    static class KafkaAmisConfig {

        @Bean(destroyMethod = "close")
        KafkaAlertEventPublisher kafkaAlertEventPublisher(
                @Value("${kex.agent.amis.kafka.bootstrap-servers:localhost:9092}") String bootstrapServers) {
            return new KafkaAlertEventPublisher(bootstrapServers);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("shared-memory")
    static class JdbcAmisConfig {

        @Bean
        AmisStore jdbcAmisStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
            return new JdbcAmisStore(jdbcTemplate, objectMapper);
        }

        @Bean(name = "amisReconcileLock")
        CycleLock jdbcAmisReconcileLock(JdbcTemplate jdbcTemplate, ObjectProvider<Clock> clock) {
            return new JdbcCycleLock("amis-prometheus-reconcile", jdbcTemplate,
                    clock.getIfAvailable(Clock::systemUTC), Duration.ofMinutes(2));
        }
    }
}
