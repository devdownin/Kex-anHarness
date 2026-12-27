// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

import com.kex.agent.amis.AmisModels.OutboxRecord;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringSerializer;

/**
 * Adaptateur Kafka opt-in de l'Outbox AMIS (§12.1) adossé directement à {@code kafka-clients}
 * (aucune autoconfiguration {@code spring-kafka}). Publie chaque événement sur son topic dédié
 * avec clé de partition {@code tenant_id:canonical_key} et en-tête {@code X-Idempotency-Key}.
 */
public final class KafkaAlertEventPublisher implements AlertEventPublisher, AutoCloseable {

    private static final Duration SEND_TIMEOUT = Duration.ofSeconds(5);

    private final Producer<String, String> producer;

    public KafkaAlertEventPublisher(String bootstrapServers) {
        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        props.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        props.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, "5");
        this.producer = new KafkaProducer<>(props);
    }

    KafkaAlertEventPublisher(Producer<String, String> producer) {
        this.producer = producer;
    }

    @Override
    public PublishResult publish(OutboxRecord record) {
        try {
            ProducerRecord<String, String> pr = new ProducerRecord<>(
                    record.topic(), record.partitionKey(), record.payloadJson());
            if (record.eventId() != null) {
                pr.headers().add(new RecordHeader("X-Idempotency-Key",
                        record.eventId().getBytes(StandardCharsets.UTF_8)));
            }
            if (record.tenantId() != null) {
                pr.headers().add(new RecordHeader("X-Tenant-Id",
                        record.tenantId().getBytes(StandardCharsets.UTF_8)));
            }
            producer.send(pr).get(SEND_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            return PublishResult.ok();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return PublishResult.retryableError("Publication Kafka interrompue");
        } catch (Exception ex) {
            return PublishResult.retryableError("Erreur Kafka : " + ex.getMessage());
        }
    }

    @Override
    public void close() {
        producer.close(Duration.ofSeconds(3));
    }
}
