// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.CycleLock;
import com.kex.agent.supervision.JdbcCycleLock;
import com.kex.agent.supervision.LocalCycleLock;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Câblage du domaine Manifest Management, tout entier sous {@code kex.agent.argos.manifests.enabled}.
 * Le magasin et le verrou suivent le profil, comme la supervision : en base sous
 * {@code shared-memory}, en mémoire sinon.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "kex.agent.argos.manifests", name = "enabled", havingValue = "true")
class ManifestConfig {

    private static final Logger log = LoggerFactory.getLogger(ManifestConfig.class);
    static final String LOCK_NAME = "argos-manifest-catch-up";

    @Bean
    @ConditionalOnMissingBean(ManifestStore.class)
    ManifestStore inMemoryManifestStore() {
        return new InMemoryManifestStore();
    }

    @Bean
    ManifestService manifestService(ManifestStore store, ObjectMapper objectMapper, Clock clock,
                                    ApplicationEventPublisher events) {
        return new ManifestService(store, objectMapper, clock, events);
    }

    /** Absent sans adresse de dépôt : le rattrapage et l'événement en dépendent, le {@code POST} non. */
    @Bean
    @ConditionalOnExpression("!'${kex.agent.argos.manifests.repository-url:}'.isBlank()")
    ManifestCatchUp manifestCatchUp(ManifestProperties properties, ManifestService manifests,
                                    ObjectMapper objectMapper, ObjectProvider<JdbcTemplate> jdbc, Clock clock) {
        JdbcTemplate jdbcTemplate = jdbc.getIfAvailable();
        CycleLock lock = jdbcTemplate == null ? new LocalCycleLock()
                : new JdbcCycleLock(LOCK_NAME, jdbcTemplate, clock, properties.lockAtMostFor());
        return new ManifestCatchUp(repository(properties, objectMapper), manifests, lock);
    }

    @Bean
    ManifestStartupCatchUp manifestStartupCatchUp(ManifestProperties properties,
                                                  ObjectProvider<ManifestCatchUp> manifestCatchUp) {
        if (!properties.hasRepository()) {
            log.warn("ARGOS : réception des manifestes sans dépôt (kex.agent.argos.manifests.repository-url vide) ;"
                    + " seul le POST reçoit, rien n'est rattrapé");
        }
        return new ManifestStartupCatchUp(properties.catchUpOnStartup()
                ? Optional.ofNullable(manifestCatchUp.getIfAvailable()) : Optional.empty());
    }

    static ManifestRepositoryClient repository(ManifestProperties properties, ObjectMapper objectMapper) {
        return new ManifestRepositoryClient(properties.repositoryUrl(), properties.repositoryTimeout(), objectMapper);
    }

    /** Le rattrapage au démarrage, hors du fil de démarrage : un dépôt lent ne retarde pas l'agent. */
    static final class ManifestStartupCatchUp {

        private final Optional<ManifestCatchUp> catchUp;

        ManifestStartupCatchUp(Optional<ManifestCatchUp> catchUp) {
            this.catchUp = catchUp;
        }

        @EventListener(ApplicationReadyEvent.class)
        void onReady() {
            catchUp.ifPresent(c -> Thread.ofVirtual().name("argos-manifest-catch-up").start(c::run));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @Profile("shared-memory")
    static class JdbcManifestConfig {

        @Bean
        ManifestStore jdbcManifestStore(JdbcTemplate jdbcTemplate) {
            return new JdbcManifestStore(jdbcTemplate);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "kex.agent.argos.manifests.events", name = "enabled", havingValue = "true")
    static class EventConfig {

        @Bean
        ManifestEventListener manifestEventListener(ManifestProperties properties, ManifestService manifests,
                                                    ObjectMapper objectMapper) {
            ManifestProperties.Events events = properties.events();
            if (!properties.hasRepository() || events.bootstrapServers().isBlank()) {
                throw new IllegalStateException("kex.agent.argos.manifests.events.enabled demande "
                        + "kex.agent.argos.manifests.repository-url et kex.agent.argos.manifests.events.bootstrap-servers :"
                        + " l'événement ne porte qu'un chemin, le manifeste se relit dans le dépôt");
            }
            Map<String, Object> config = Map.of(
                    ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, events.bootstrapServers(),
                    ConsumerConfig.GROUP_ID_CONFIG, events.groupId(),
                    ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                    ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                    ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                    ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
            return new ManifestEventListener(() -> new KafkaConsumer<>(config), events.topic(),
                    repository(properties, objectMapper), manifests, objectMapper, events.pollTimeout(),
                    events.retryBackoff());
        }

        @Bean
        ManifestEventsHealthIndicator argosManifestEventsHealthIndicator(ManifestEventListener listener) {
            return new ManifestEventsHealthIndicator(listener);
        }

        @Bean
        MeterBinder argosManifestEventsMetrics(ManifestEventListener listener) {
            return registry -> Gauge.builder("kex.argos.manifest.events.up", listener,
                            l -> l.isRunning() && l.lastFailure() == null ? 1 : 0)
                    .description("1 si la lecture des manifestes publiés avance, 0 sinon").register(registry);
        }
    }
}
