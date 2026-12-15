// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.MockConsumer;
import org.apache.kafka.clients.consumer.internals.AutoOffsetResetStrategy;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Le consommateur sur un {@link MockConsumer} : ce qui compte est quand le décalage avance. */
class ManifestEventListenerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TOPIC = "argos.manifests.published";
    private static final TopicPartition PARTITION = new TopicPartition(TOPIC, 0);

    private final MockConsumer<String, String> consumer = new MockConsumer<>(AutoOffsetResetStrategy.EARLIEST.name());
    private final ManifestRepositoryClient repository = mock(ManifestRepositoryClient.class);
    private final ManifestService service = new ManifestService(new InMemoryManifestStore(), MAPPER,
            Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC));
    private final ManifestEventListener listener = new ManifestEventListener(() -> consumer, TOPIC, repository,
            service, MAPPER, Duration.ofMillis(10), Duration.ZERO);

    @BeforeEach
    void assign() {
        consumer.assign(List.of(PARTITION));
        consumer.updateBeginningOffsets(Map.of(PARTITION, 0L));
    }

    private static String event(String commit) {
        return "{\"component_id\":\"order-service\",\"commit\":\"" + commit + "\",\"content_hash\":\"sha256:x\","
                + "\"location\":\"/manifests/order-service/" + commit + ".json\",\"signature\":null,"
                + "\"published_at\":\"2026-12-10T11:00:00Z\"}";
    }

    private void send(long offset, String value) {
        consumer.addRecord(new ConsumerRecord<>(TOPIC, 0, offset, "order-service", value));
    }

    private Long committed() {
        var offsets = consumer.committed(java.util.Set.of(PARTITION));
        return offsets.get(PARTITION) == null ? null : offsets.get(PARTITION).offset();
    }

    @Test
    void l_evenement_fait_relire_le_manifeste_dans_le_depot_puis_avance_le_decalage() throws IOException {
        when(repository.fetch("/manifests/order-service/c1.json")).thenReturn(ManifestServiceTest.manifest("c1"));
        send(0, event("c1"));

        listener.pollOnce(consumer);

        assertThat(service.current()).singleElement().satisfies(m -> {
            assertThat(m.origin()).isEqualTo(ManifestOrigin.EVENT);
            assertThat(m.publishedAt()).isEqualTo(Instant.parse("2026-12-10T11:00:00Z"));
        });
        assertThat(committed()).isEqualTo(1L);
    }

    @Test
    void un_depot_injoignable_fait_relire_le_meme_evenement() throws IOException {
        when(repository.fetch(anyString())).thenThrow(new IllegalStateException("connexion refusée"));
        send(0, event("c1"));

        listener.pollOnce(consumer);

        assertThat(committed()).isNull();
        assertThat(consumer.position(PARTITION)).isZero();
        assertThat(service.current()).isEmpty();
    }

    @Test
    void un_evenement_illisible_ou_incomplet_est_ecarte_sans_bloquer_la_partition() throws IOException {
        when(repository.fetch("/manifests/order-service/c2.json")).thenReturn(ManifestServiceTest.manifest("c2"));
        send(0, "pas du json");
        send(1, "{\"component_id\":\"order-service\"}");
        send(2, event("c2"));

        listener.pollOnce(consumer);

        assertThat(committed()).isEqualTo(3L);
        assertThat(service.current()).extracting(ReceivedManifest::commit).containsExactly("c2");
    }

    @Test
    void un_manifeste_deja_connu_n_est_pas_relu() throws IOException {
        service.receive(ManifestServiceTest.manifest("c1"), ManifestOrigin.API, null, null, null);
        send(0, event("c1"));

        listener.pollOnce(consumer);

        verify(repository, never()).fetch(anyString());
        assertThat(committed()).isEqualTo(1L);
    }

    @Test
    void un_manifeste_refuse_est_ecarte_et_le_decalage_avance() {
        when(repository.fetch("/manifests/order-service/c1.json")).thenReturn("{\"schema_version\":\"9.0.0\"}");
        send(0, event("c1"));

        listener.pollOnce(consumer);

        assertThat(committed()).isEqualTo(1L);
        assertThat(service.current()).isEmpty();
    }

    @Test
    void le_consommateur_demarre_et_s_arrete_proprement() {
        MockConsumer<String, String> fresh = new MockConsumer<>(AutoOffsetResetStrategy.EARLIEST.name());
        ManifestEventListener running = new ManifestEventListener(() -> fresh, TOPIC, repository, service, MAPPER,
                Duration.ofMillis(10), Duration.ZERO);

        running.start();
        assertThat(running.isRunning()).isTrue();
        running.stop();

        assertThat(running.isRunning()).isFalse();
        assertThat(fresh.closed()).isTrue();
    }
}
