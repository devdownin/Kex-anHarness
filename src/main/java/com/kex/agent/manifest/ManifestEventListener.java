// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Consommateur de l'événement « manifeste publié » ({@code argos.manifests.published}, clé
 * {@code component_id}). L'événement n'est qu'un signal : le manifeste est relu dans le dépôt, au
 * chemin relatif qu'il cite, et c'est ce document-là qui est reçu, empreinte recalculée.
 *
 * <p>Un groupe de consommateurs plutôt qu'un verrou : Kafka donne déjà chaque partition à une seule
 * réplique. Le décalage n'avance qu'après traitement ; un dépôt injoignable fait relire le même
 * événement après une pause, un événement ou un manifeste invalide est écarté (relu, il le serait
 * encore) et noté.
 *
 * <p>Une erreur imprévue (base coupée, groupe perdu) ne termine pas la lecture : le consommateur est
 * recréé après une pause croissante et reprend au dernier décalage validé. Il s'arrêtait jusqu'au
 * redémarrage de l'agent, qui se disait en bonne santé ; {@link #lastFailure()} le dit désormais.
 */
public class ManifestEventListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ManifestEventListener.class);

    private final Supplier<Consumer<String, String>> consumerFactory;
    private final String topic;
    private final ManifestRepositoryClient repository;
    private final ManifestService manifests;
    private final ObjectMapper objectMapper;
    private final Duration pollTimeout;
    private final Duration retryBackoff;

    /** Au-delà, une base revenue attendrait trop longtemps. */
    private static final int MAX_BACKOFF_FACTOR = 8;

    private volatile CountDownLatch stopped = new CountDownLatch(0);
    private volatile String lastFailure;
    private volatile boolean running;
    private volatile Consumer<String, String> consumer;
    private Thread worker;

    public ManifestEventListener(Supplier<Consumer<String, String>> consumerFactory, String topic,
                                 ManifestRepositoryClient repository, ManifestService manifests,
                                 ObjectMapper objectMapper, Duration pollTimeout, Duration retryBackoff) {
        this.consumerFactory = consumerFactory;
        this.topic = topic;
        this.repository = repository;
        this.manifests = manifests;
        this.objectMapper = objectMapper;
        this.pollTimeout = pollTimeout;
        this.retryBackoff = retryBackoff;
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        stopped = new CountDownLatch(1);
        worker = Thread.ofVirtual().name("argos-manifest-events").start(this::loop);
    }

    @Override
    public synchronized void stop() {
        running = false;
        stopped.countDown();
        Consumer<String, String> current = consumer;
        if (current != null) {
            current.wakeup();
        }
        if (worker != null) {
            try {
                worker.join(Duration.ofSeconds(10));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Type de l'erreur qui interrompt la lecture, {@code null} quand elle avance. */
    public String lastFailure() {
        return lastFailure;
    }

    private void loop() {
        int failures = 0;
        while (running) {
            try (Consumer<String, String> c = consumerFactory.get()) {
                consumer = c;
                c.subscribe(List.of(topic));
                while (running) {
                    pollOnce(c);
                    failures = 0;
                    lastFailure = null;
                }
            } catch (WakeupException stopping) {
                return; // stop() : sortie normale.
            } catch (RuntimeException e) {
                failures++;
                lastFailure = e.getClass().getSimpleName();
                Duration delay = retryBackoff.multipliedBy(Math.min(1L << Math.min(failures - 1, 10), MAX_BACKOFF_FACTOR));
                log.error("Lecture des manifestes ARGOS interrompue, reprise dans {} : {}", delay, e.getMessage(), e);
                pause(delay);
            }
        }
    }

    /** Une passe : traite, avance les décalages traités, et s'arrête sur la première panne passagère. */
    void pollOnce(Consumer<String, String> c) {
        ConsumerRecords<String, String> records = c.poll(pollTimeout);
        Map<TopicPartition, OffsetAndMetadata> done = new HashMap<>();
        boolean retry = false;
        for (TopicPartition partition : records.partitions()) {
            for (ConsumerRecord<String, String> rec : records.records(partition)) {
                if (!handle(rec)) {
                    c.seek(partition, rec.offset());
                    retry = true;
                    break;
                }
                done.put(partition, new OffsetAndMetadata(rec.offset() + 1));
            }
        }
        if (!done.isEmpty()) {
            c.commitSync(done);
        }
        if (retry) {
            pause(retryBackoff);
        }
    }

    /** {@code false} = à relire plus tard (dépôt injoignable) ; {@code true} = traité ou écarté. */
    boolean handle(ConsumerRecord<String, String> rec) {
        JsonNode event;
        try {
            event = objectMapper.readTree(rec.value() == null ? "" : rec.value());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("Événement de manifeste illisible écarté ({}@{}) : {}", rec.partition(), rec.offset(),
                    e.getOriginalMessage());
            return true;
        }
        String componentId = event == null ? null : event.path("component_id").asText(null);
        String commit = event == null ? null : event.path("commit").asText(null);
        String location = event == null ? null : event.path("location").asText(null);
        if (componentId == null || commit == null || location == null) {
            log.warn("Événement de manifeste incomplet écarté ({}@{}) : component_id, commit et location attendus",
                    rec.partition(), rec.offset());
            return true;
        }
        if (manifests.knows(componentId, commit)) {
            return true;
        }
        String document;
        try {
            document = repository.fetch(location);
        } catch (IllegalArgumentException outsideRepository) {
            log.warn("Événement de manifeste écarté : {}", outsideRepository.getMessage());
            return true;
        } catch (RuntimeException unreachable) {
            log.warn("Dépôt des manifestes injoignable pour {} ; nouvel essai dans {} : {}", location, retryBackoff,
                    unreachable.getMessage());
            return false;
        }
        try {
            manifests.receive(document, ManifestOrigin.EVENT, location, event.path("signature").asText(null),
                    instant(event.path("published_at").asText(null)));
        } catch (ManifestRejectedException | ManifestConflictException e) {
            log.warn("Manifeste {} écarté : {}", location, e.getMessage());
        }
        return true;
    }

    /** Un arrêt demandé pendant la pause l'interrompt : l'agent n'attend pas sa fin pour s'éteindre. */
    private void pause(Duration delay) {
        try {
            stopped.await(delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    private static Instant instant(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
