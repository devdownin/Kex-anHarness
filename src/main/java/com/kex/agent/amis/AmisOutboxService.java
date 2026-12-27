// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.OutboxRecord;
import com.kex.agent.amis.AmisModels.OutboxStatus;

/**
 * Moteur d'Outbox shardée à baux (§12.2) :
 * <ul>
 *   <li>chaque événement reçoit un shard déterministe {@code sha256(partitionKey) mod N} (N = 16
 *       par défaut), préservant l'ordre par {@code tenant_id:canonical_key} au sein d'un shard ;</li>
 *   <li>les workers prélèvent des lots avec bail ({@code leasedUntil = now + 60s}), publient hors
 *       verrou via {@link AlertEventPublisher}, puis marquent {@code PUBLISHED} ou replanifient en
 *       backoff exponentiel jusqu'à {@code DEAD_LETTER} ;</li>
 *   <li>un worker interrompu brutalement est automatiquement repris à l'expiration de son bail ;</li>
 *   <li>inclut {@link ConsumerSequenceGuard} pour appliquer côté consommateur la garde
 *       {@code instanceSeq} + idempotence par {@code eventId}.</li>
 * </ul>
 */
public final class AmisOutboxService {

    public static final int DEFAULT_SHARD_COUNT = 16;
    public static final Duration DEFAULT_LEASE_DURATION = Duration.ofSeconds(60);
    public static final int DEFAULT_MAX_ATTEMPTS = 5;

    public static final String TOPIC_RAW = "argos.monitoring.raw";
    public static final String TOPIC_NORMALIZED = "argos.monitoring.normalized";
    public static final String TOPIC_HEALTH = "argos.monitoring.health";
    public static final String TOPIC_QUARANTINE = "argos.monitoring.quarantine";

    public record DrainSummary(int leased, int published, int rescheduled, int deadLettered) {}

    public enum SequenceDecision { ACCEPT, DUPLICATE_IGNORED, GAP_DETECTED }

    /**
     * Garde consommateur §12.2 : garantit l'idempotence (par {@code eventId} et
     * {@code instanceSeq <= lastApplied}) et signale tout trou de séquence
     * ({@code incoming > lastApplied + 1}) afin que le consommateur relise {@code GET /alerts/{id}}.
     */
    public static final class ConsumerSequenceGuard {
        private final Map<String, Long> lastSeqByKey = new ConcurrentHashMap<>();
        private final Set<String> seenEventIds = ConcurrentHashMap.newKeySet();

        public synchronized SequenceDecision evaluate(String tenantId, String canonicalKey,
                                                      String eventId, long incomingSeq) {
            if (eventId != null && seenEventIds.contains(eventId)) {
                return SequenceDecision.DUPLICATE_IGNORED;
            }
            String composite = tenantId + ":" + canonicalKey;
            Long last = lastSeqByKey.get(composite);
            if (last != null && incomingSeq <= last) {
                if (eventId != null) seenEventIds.add(eventId);
                return SequenceDecision.DUPLICATE_IGNORED;
            }
            if (last != null && incomingSeq > last + 1L) {
                return SequenceDecision.GAP_DETECTED;
            }
            lastSeqByKey.put(composite, incomingSeq);
            if (eventId != null) seenEventIds.add(eventId);
            return SequenceDecision.ACCEPT;
        }

        /** Resynchronise la séquence après relecture autoritative de {@code GET /alerts/{id}}. */
        public synchronized void syncFromAuthoritative(String tenantId, String canonicalKey, long authoritativeSeq) {
            String composite = tenantId + ":" + canonicalKey;
            lastSeqByKey.merge(composite, authoritativeSeq, Math::max);
        }
    }

    private final AmisStore store;
    private final AlertEventPublisher publisher;
    private final ObjectMapper mapper;
    private final AmisMetrics metrics;
    private final Clock clock;
    private final int shardCount;
    private final Duration leaseDuration;
    private final int maxAttempts;

    public AmisOutboxService(AmisStore store, AlertEventPublisher publisher, ObjectMapper mapper,
                             AmisMetrics metrics, Clock clock) {
        this(store, publisher, mapper, metrics, clock,
                DEFAULT_SHARD_COUNT, DEFAULT_LEASE_DURATION, DEFAULT_MAX_ATTEMPTS);
    }

    public AmisOutboxService(AmisStore store, AlertEventPublisher publisher, ObjectMapper mapper,
                             AmisMetrics metrics, Clock clock,
                             int shardCount, Duration leaseDuration, int maxAttempts) {
        this.store = store;
        this.publisher = publisher;
        this.mapper = mapper;
        this.metrics = metrics;
        this.clock = clock;
        this.shardCount = Math.max(1, shardCount);
        this.leaseDuration = leaseDuration == null ? DEFAULT_LEASE_DURATION : leaseDuration;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    public int shardFor(String partitionKey) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest((partitionKey == null ? "" : partitionKey).getBytes(StandardCharsets.UTF_8));
            int val = ((hash[0] & 0x7F) << 24) | ((hash[1] & 0xFF) << 16)
                    | ((hash[2] & 0xFF) << 8) | (hash[3] & 0xFF);
            return val % shardCount;
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public OutboxRecord enqueueAlertEvent(AlertEvent event) {
        String partitionKey = event.tenantId() + ":" + event.alert().canonicalKey();
        String payload;
        try {
            payload = mapper.writeValueAsString(event);
        } catch (Exception ex) {
            throw new IllegalStateException("Sérialisation AlertEvent pour outbox impossible", ex);
        }
        return enqueue(event.tenantId(), partitionKey, TOPIC_NORMALIZED, event.eventId(), payload);
    }

    public OutboxRecord enqueue(String tenantId, String partitionKey, String topic,
                                String eventId, String payloadJson) {
        Instant now = clock.instant();
        OutboxRecord rec = new OutboxRecord(
                UUID.randomUUID().toString(),
                tenantId,
                shardFor(partitionKey),
                partitionKey,
                topic,
                eventId,
                payloadJson,
                OutboxStatus.PENDING,
                null,
                null,
                0,
                now,
                null,
                now,
                null);
        return store.saveOutbox(rec);
    }

    /**
     * Prélève et publie jusqu'à {@code batchSize} événements sur un shard donné. Publication
     * effectuée hors verrou de base ; en cas d'échec, replanifie en backoff exponentiel ou bascule
     * en {@code DEAD_LETTER}.
     */
    public DrainSummary drainShard(int shard, String workerId, int batchSize) {
        Instant now = clock.instant();
        List<OutboxRecord> leased = store.leaseOutboxBatch(
                shard, workerId, now, now.plus(leaseDuration), Math.max(1, batchSize));
        int published = 0;
        int rescheduled = 0;
        int deadLettered = 0;
        for (OutboxRecord rec : leased) {
            AlertEventPublisher.PublishResult res;
            try {
                res = publisher.publish(rec);
            } catch (RuntimeException ex) {
                res = AlertEventPublisher.PublishResult.retryableError(ex.getMessage());
            }
            Instant doneAt = clock.instant();
            if (res.delivered()) {
                store.markOutboxPublished(rec.id(), doneAt);
                metrics.recordOutboxDelivery(rec.tenantId(), rec.topic(), "published");
                published++;
            } else if (!res.retryable() || rec.attempts() >= maxAttempts) {
                store.rescheduleOutbox(rec.id(), OutboxStatus.DEAD_LETTER, doneAt, truncate(res.error()));
                metrics.recordOutboxDelivery(rec.tenantId(), rec.topic(), "dead_letter");
                deadLettered++;
            } else {
                long backoffSec = Math.min(300L, 5L * (1L << Math.min(6, rec.attempts() - 1)));
                store.rescheduleOutbox(rec.id(), OutboxStatus.PENDING,
                        doneAt.plusSeconds(backoffSec), truncate(res.error()));
                metrics.recordOutboxDelivery(rec.tenantId(), rec.topic(), "retry");
                rescheduled++;
            }
        }
        return new DrainSummary(leased.size(), published, rescheduled, deadLettered);
    }

    public DrainSummary drainAllShards(String workerId, int batchSizePerShard) {
        int leased = 0;
        int published = 0;
        int rescheduled = 0;
        int deadLettered = 0;
        for (int shard = 0; shard < shardCount; shard++) {
            DrainSummary s = drainShard(shard, workerId, batchSizePerShard);
            leased += s.leased();
            published += s.published();
            rescheduled += s.rescheduled();
            deadLettered += s.deadLettered();
        }
        return new DrainSummary(leased, published, rescheduled, deadLettered);
    }

    public long pendingCount(String tenantId) {
        return store.countOutboxPending(tenantId);
    }

    public long oldestPendingAgeSeconds(String tenantId) {
        return store.oldestOutboxPendingCreatedAt(tenantId)
                .map(oldest -> Math.max(0L, Duration.between(oldest, clock.instant()).toSeconds()))
                .orElse(0L);
    }

    private static String truncate(String err) {
        if (err == null) return null;
        return err.length() > 500 ? err.substring(0, 500) : err;
    }
}
