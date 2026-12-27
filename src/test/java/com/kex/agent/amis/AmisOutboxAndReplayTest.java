// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.FieldMapping;
import com.kex.agent.amis.AmisModels.OutboxRecord;
import com.kex.agent.amis.AmisModels.OutboxStatus;
import com.kex.agent.amis.AmisModels.ParserLifecycleState;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.ReplayJob;
import com.kex.agent.amis.AmisModels.ReplayJobStatus;
import com.kex.agent.amis.AmisModels.ReplayMode;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.tools.ToolOutputScrubber;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests Lot 4 : Outbox shardée à baux + reprise après expiration + dead-letter + adaptateur Kafka
 * opt-in ({@link KafkaAlertEventPublisher}) + {@link AmisOutboxService.ConsumerSequenceGuard} +
 * moteur de replay borné/annulable ({@link AmisReplayService}) avec garde anti-désordre.
 */
class AmisOutboxAndReplayTest {

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant start) {
            this.current = start;
        }

        void advance(Duration d) {
            current = current.plus(d);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    @Test
    void outbox_shardee_reprise_bail_expire_dead_letter_kafka_et_garde_sequence_consommateur() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-27T10:00:00Z"));
        InMemoryAmisStore store = new InMemoryAmisStore();
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());

        // 1. Adaptateur Kafka opt-in vérifié via MockProducer
        MockProducer<String, String> mockProducer = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer());
        KafkaAlertEventPublisher kafkaPub = new KafkaAlertEventPublisher(mockProducer);
        AmisOutboxService outbox = new AmisOutboxService(store, kafkaPub, mapper, metrics, clock,
                16, Duration.ofSeconds(60), 2);

        OutboxRecord r1 = outbox.enqueue("tenant-a", "tenant-a:sha256:abc",
                AmisOutboxService.TOPIC_NORMALIZED, "ev-1", "{\"hello\":1}");
        assertThat(r1.shard()).isBetween(0, 15);
        assertThat(outbox.pendingCount("tenant-a")).isEqualTo(1);

        // Simulation panne worker-1 : il prend le bail puis meurt avant de marquer PUBLISHED
        List<OutboxRecord> leasedByDeadWorker = store.leaseOutboxBatch(
                r1.shard(), "worker-1", clock.instant(), clock.instant().plusSeconds(60), 10);
        assertThat(leasedByDeadWorker).hasSize(1);

        // Tant que le bail (60s) n'est pas expiré, worker-2 ne peut pas reprendre l'élément
        assertThat(outbox.drainShard(r1.shard(), "worker-2", 10).leased()).isZero();

        // Après expiration du bail (+65s), worker-2 reprend et publie sur Kafka !
        clock.advance(Duration.ofSeconds(65));
        AmisOutboxService.DrainSummary drained = outbox.drainShard(r1.shard(), "worker-2", 10);
        assertThat(drained.published()).isEqualTo(1);
        assertThat(outbox.pendingCount("tenant-a")).isZero();
        assertThat(mockProducer.history()).hasSize(1);
        var sent = mockProducer.history().getFirst();
        assertThat(sent.topic()).isEqualTo(AmisOutboxService.TOPIC_NORMALIZED);
        assertThat(sent.key()).isEqualTo("tenant-a:sha256:abc");
        assertThat(new String(sent.headers().lastHeader("X-Idempotency-Key").value(), StandardCharsets.UTF_8))
                .isEqualTo("ev-1");

        // 2. Backoff + DEAD_LETTER après maxAttempts = 2
        AtomicBoolean shouldFail = new AtomicBoolean(true);
        AmisOutboxService flakyOutbox = new AmisOutboxService(store,
                rec -> shouldFail.get()
                        ? AlertEventPublisher.PublishResult.retryableError("broker down")
                        : AlertEventPublisher.PublishResult.ok(),
                mapper, metrics, clock, 16, Duration.ofSeconds(60), 2);
        OutboxRecord r2 = flakyOutbox.enqueue("tenant-a", "tenant-a:sha256:fail",
                AmisOutboxService.TOPIC_NORMALIZED, "ev-2", "{}");
        assertThat(flakyOutbox.drainShard(r2.shard(), "w", 10).rescheduled()).isEqualTo(1);
        clock.advance(Duration.ofSeconds(10));
        assertThat(flakyOutbox.drainShard(r2.shard(), "w", 10).deadLettered()).isEqualTo(1);
        assertThat(store.listOutbox("tenant-a", OutboxStatus.DEAD_LETTER, 10)).hasSize(1);

        // 3. Garde consommateur instanceSeq (§12.2)
        var guard = new AmisOutboxService.ConsumerSequenceGuard();
        assertThat(guard.evaluate("tenant-a", "k1", "e1", 1))
                .isEqualTo(AmisOutboxService.SequenceDecision.ACCEPT);
        assertThat(guard.evaluate("tenant-a", "k1", "e1", 1))
                .isEqualTo(AmisOutboxService.SequenceDecision.DUPLICATE_IGNORED);
        assertThat(guard.evaluate("tenant-a", "k1", "e3", 3))
                .isEqualTo(AmisOutboxService.SequenceDecision.GAP_DETECTED);
        guard.syncFromAuthoritative("tenant-a", "k1", 3);
        assertThat(guard.evaluate("tenant-a", "k1", "e4", 4))
                .isEqualTo(AmisOutboxService.SequenceDecision.ACCEPT);
    }

    @Test
    void replay_dry_run_puis_apply_idempotent_anti_desordre_quota_et_annulation() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-27T10:00:00Z"));
        InMemoryAmisStore store = new InMemoryAmisStore();
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        AmisProperties props = AmisProperties.DEFAULTS;
        AmisSecretStore secrets = new AmisSecretStore(props, clock);
        AmisAuditService audit = new AmisAuditService(store, clock);
        AmisMetrics metrics = new AmisMetrics(new SimpleMeterRegistry());
        SourceRegistryService sources = new SourceRegistryService(store, new AmisEndpointValidator(props),
                secrets, audit, metrics, props, clock);
        DeclarativeParserService dslService = new DeclarativeParserService(store, audit, metrics, clock);
        AmisOutboxService outbox = new AmisOutboxService(store, r -> AlertEventPublisher.PublishResult.ok(),
                mapper, metrics, clock);
        ParserRegistry parsers = new ParserRegistry(List.of(new AlertmanagerV4Parser(), new GenericAlertParser()));
        CanonicalNormalizer normalizer = new CanonicalNormalizer(props, new ToolOutputScrubber());
        AlertLifecycleService lifecycle = new AlertLifecycleService(store, parsers, normalizer, sources,
                audit, metrics, clock, dslService, outbox);
        WebhookIngestionService ingestion = new WebhookIngestionService(store, secrets, sources, lifecycle,
                audit, metrics, new ToolOutputScrubber(), props, mapper, clock);
        AmisReplayService replay = new AmisReplayService(store, parsers, dslService, normalizer, lifecycle,
                secrets, audit, metrics, mapper, clock);

        var src = sources.create("tenant-a", "admin", new SourceRegistryService.CreateSourceCommand(
                "am-rep", "AM Replay", SourceType.ALERTMANAGER, null, null, "PRODUCTION", null,
                true, null, null, null, null, null, Map.of(), List.of(), Map.of(), null, null, null,
                null, null, null, null, null, null, null, null, List.of(), null));

        // 1. Payload inconnu mis en quarantaine (t = 10:00)
        String customJson = "{\"customType\":\"V1\",\"code\":\"CpuHot\",\"state\":\"firing\",\"sev\":\"critical\",\"started\":\"2026-12-27T09:55:00Z\"}";
        ingestion.ingest(new WebhookIngestionService.InboundRequest(
                src.source().webhookEndpointId(), "Bearer " + src.issuedWebhookSecret(),
                null, null, "application/json", null, "10.0.0.1", customJson.getBytes(StandardCharsets.UTF_8)));
        assertThat(store.listQuarantine("tenant-a", QuarantineStatus.OPEN, null, 10)).hasSize(1);
        String structureHash = store.listQuarantine("tenant-a", QuarantineStatus.OPEN, null, 10)
                .getFirst().structureHash();

        // 2. Création et promotion d'un parseur déclaratif pour ce format
        var def = dslService.createDraft("tenant-a", "alice", new DeclarativeParserService.CreateDeclarativeParserCommand(
                "custom-v1", "1.0.0", 50, null, null, List.of("/customType", "/code"), null,
                new FieldMapping("/code", List.of(), null),
                new FieldMapping("/state", List.of(), null),
                new FieldMapping("/sev", List.of(), null),
                new FieldMapping("/started", List.of(), null),
                null, null, null, Map.of("severity", "/sev"), Map.of()));
        dslService.transition("tenant-a", "alice", def.id(), ParserLifecycleState.TESTED, null,
                List.of(mapper.readTree(customJson)));
        dslService.transition("tenant-a", "alice", def.id(), ParserLifecycleState.SHADOW, null, null);
        dslService.transition("tenant-a", "bob", def.id(), ParserLifecycleState.ACTIVE, "ok", null);

        // 3. DRY_RUN : succès simulé sans mutation ni clôture de quarantaine
        ReplayJob dry = replay.createAndRun("tenant-a", "op", new AmisReplayService.CreateReplayJobCommand(
                ReplayMode.DRY_RUN, src.source().id(), structureHash, null, null, null,
                "custom-v1", "1.0.0", 100, "Validation à blanc"));
        assertThat(dry.status()).isEqualTo(ReplayJobStatus.COMPLETED);
        assertThat(dry.succeeded()).isEqualTo(1);
        assertThat(store.listAlertInstances("tenant-a", null, null, null, 10)).isEmpty();
        assertThat(store.listQuarantine("tenant-a", QuarantineStatus.OPEN, null, 10)).hasSize(1);

        // 4. APPLY : émet l'alerte avec EventOrigin.REPLAY et clôture la quarantaine en REPLAYED
        ReplayJob applied = replay.createAndRun("tenant-a", "op", new AmisReplayService.CreateReplayJobCommand(
                ReplayMode.APPLY, src.source().id(), structureHash, null, null, null,
                "custom-v1", "1.0.0", 100, "Rattrapage quarantaine"));
        assertThat(applied.status()).isEqualTo(ReplayJobStatus.COMPLETED);
        assertThat(applied.succeeded()).isEqualTo(1);
        assertThat(store.listQuarantine("tenant-a", QuarantineStatus.REPLAYED, null, 10)).hasSize(1);
        assertThat(store.listEvents("tenant-a", null, 10).getFirst().provenance().origin())
                .isEqualTo(EventOrigin.REPLAY);

        // 5. Sécurité anti-désordre (§13.2) : on résout CpuHot à 10:10, puis on rejoue un vieux payload 09:55
        clock.advance(Duration.ofMinutes(10));
        String resolvedPayload = """
                {"version":"4","status":"resolved","receiver":"ops","alerts":[
                  {"status":"resolved","labels":{"alertname":"CpuHot","severity":"critical"},
                   "startsAt":"2026-12-27T09:55:00Z","endsAt":"2026-12-27T10:10:00Z"}]}""";
        ingestion.ingest(new WebhookIngestionService.InboundRequest(
                src.source().webhookEndpointId(), "Bearer " + src.issuedWebhookSecret(),
                null, null, "application/json", null, "10.0.0.1", resolvedPayload.getBytes(StandardCharsets.UTF_8)));
        AlertInstance resolved = store.listAlertInstances("tenant-a", null, null, null, 10).getFirst();
        assertThat(resolved.status()).isEqualTo(AlertStatus.RESOLVED);

        // Re-met une entrée quarantaine plus ancienne et rejoue -> NE DOIT PAS rouvrir l'alerte !
        var oldQ = store.listQuarantine("tenant-a", QuarantineStatus.REPLAYED, null, 10).getFirst();
        store.saveQuarantine(new AmisModels.QuarantineItem(
                "q-old", oldQ.tenantId(), oldQ.sourceId(), oldQ.sourceKey(), oldQ.rawNotificationId(),
                oldQ.reason(), QuarantineStatus.OPEN, oldQ.structureHash(), oldQ.detectorVersion(),
                oldQ.attemptedParsers(), oldQ.errorMessage(), 1, oldQ.createdAt(), oldQ.updatedAt(), null, null));
        ReplayJob noRegression = replay.createAndRun("tenant-a", "op", new AmisReplayService.CreateReplayJobCommand(
                ReplayMode.APPLY, null, null, List.of("q-old"), null, null,
                "custom-v1", "1.0.0", 10, "Test non-régression"));
        assertThat(noRegression.skipped()).isEqualTo(1);
        assertThat(store.findAlertInstanceById("tenant-a", resolved.id()).orElseThrow().status())
                .isEqualTo(AlertStatus.RESOLVED);

        // 6. Quota 1 seul APPLY actif + annulation + bornes > 7j refusées
        ReplayJob pending = replay.createJob("tenant-a", "op", new AmisReplayService.CreateReplayJobCommand(
                ReplayMode.APPLY, null, null, null, null, null, "custom-v1", "1.0.0", 10, "Job en attente"));
        assertThatThrownBy(() -> replay.createJob("tenant-a", "op", new AmisReplayService.CreateReplayJobCommand(
                ReplayMode.APPLY, null, null, null, null, null, "custom-v1", "1.0.0", 10, "Concurrent")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("déjà actif");
        ReplayJob cancelled = replay.cancel("tenant-a", "op", pending.id());
        assertThat(cancelled.status()).isEqualTo(ReplayJobStatus.CANCELLED);

        assertThatThrownBy(() -> replay.createJob("tenant-a", "op", new AmisReplayService.CreateReplayJobCommand(
                ReplayMode.DRY_RUN, null, null, null,
                clock.instant().minus(Duration.ofDays(10)), clock.instant(),
                "custom-v1", "1.0.0", 10, "Fenêtre trop large")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("7 jours");
    }
}
