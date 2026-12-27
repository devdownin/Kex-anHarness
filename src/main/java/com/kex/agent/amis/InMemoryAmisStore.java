// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.AlertTransition;
import com.kex.agent.amis.AmisModels.AuditEntry;
import com.kex.agent.amis.AmisModels.DeclarativeParserDefinition;
import com.kex.agent.amis.AmisModels.DetectionResult;
import com.kex.agent.amis.AmisModels.FormatType;
import com.kex.agent.amis.AmisModels.HealthState;
import com.kex.agent.amis.AmisModels.IngestionRejection;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.OutboxRecord;
import com.kex.agent.amis.AmisModels.OutboxStatus;
import com.kex.agent.amis.AmisModels.ParserLifecycleState;
import com.kex.agent.amis.AmisModels.ParserShadowResult;
import com.kex.agent.amis.AmisModels.QuarantineItem;
import com.kex.agent.amis.AmisModels.QuarantineReason;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.RawNotification;
import com.kex.agent.amis.AmisModels.ReplayJob;
import com.kex.agent.amis.AmisModels.ReplayJobStatus;
import com.kex.agent.amis.AmisModels.ReplayMode;
import com.kex.agent.amis.AmisModels.Severity;
import com.kex.agent.amis.AmisModels.SourceHealth;
import com.kex.agent.amis.AmisModels.UnknownFormatGroup;

/**
 * Implémentation en mémoire thread-safe d'{@link AmisStore} (profil par défaut sans base de
 * données). Garantit l'isolation stricte par {@code tenantId}, l'unicité des clés et l'audit chaîné.
 */
public final class InMemoryAmisStore implements AmisStore {

    private static final String GENESIS_HASH = "0".repeat(64);

    private final Map<String, MonitoringSource> sourcesById = new ConcurrentHashMap<>();
    private final Map<String, SourceHealth> healthBySourceId = new ConcurrentHashMap<>();
    private final Map<String, RawNotification> notificationsById = new ConcurrentHashMap<>();
    private final List<IngestionRejection> rejections = new ArrayList<>();
    private final Map<String, DetectionResult> detectionsByNotifId = new ConcurrentHashMap<>();
    private final Map<String, AlertInstance> instancesById = new ConcurrentHashMap<>();
    private final Map<String, List<AlertTransition>> transitionsByInstanceId = new ConcurrentHashMap<>();
    private final List<AlertEvent> events = new ArrayList<>();
    private final Map<String, QuarantineItem> quarantineById = new ConcurrentHashMap<>();
    private final Map<String, List<AuditEntry>> auditByTenant = new ConcurrentHashMap<>();
    private final Map<String, DeclarativeParserDefinition> declarativeParsersById = new ConcurrentHashMap<>();
    private final List<ParserShadowResult> shadowResults = new ArrayList<>();
    private final Map<String, OutboxRecord> outboxById = new ConcurrentHashMap<>();
    private final Map<String, ReplayJob> replayJobsById = new ConcurrentHashMap<>();

    @Override
    public synchronized MonitoringSource saveSource(MonitoringSource source) {
        for (MonitoringSource existing : sourcesById.values()) {
            if (existing.id().equals(source.id())) continue;
            if (existing.tenantId().equals(source.tenantId()) && existing.sourceKey().equals(source.sourceKey())) {
                throw new IllegalArgumentException(
                        "Une source avec sourceKey « " + source.sourceKey() + " » existe déjà pour ce locataire");
            }
            if (source.webhookEndpointId() != null && source.webhookEndpointId().equals(existing.webhookEndpointId())) {
                throw new IllegalArgumentException("webhookEndpointId déjà utilisé");
            }
        }
        sourcesById.put(source.id(), source);
        return source;
    }

    @Override
    public Optional<MonitoringSource> findSourceById(String tenantId, String id) {
        MonitoringSource s = sourcesById.get(id);
        return s != null && s.tenantId().equals(tenantId) ? Optional.of(s) : Optional.empty();
    }

    @Override
    public Optional<MonitoringSource> findSourceByKey(String tenantId, String sourceKey) {
        return sourcesById.values().stream()
                .filter(s -> s.tenantId().equals(tenantId) && s.sourceKey().equals(sourceKey))
                .findFirst();
    }

    @Override
    public Optional<MonitoringSource> findSourceByWebhookEndpointId(String endpointId) {
        if (endpointId == null || endpointId.isBlank()) return Optional.empty();
        return sourcesById.values().stream()
                .filter(s -> endpointId.equals(s.webhookEndpointId()))
                .findFirst();
    }

    @Override
    public List<MonitoringSource> listSources(String tenantId) {
        return sourcesById.values().stream()
                .filter(s -> s.tenantId().equals(tenantId))
                .sorted(Comparator.comparing(MonitoringSource::sourceKey))
                .toList();
    }

    @Override
    public synchronized boolean deleteSource(String tenantId, String id) {
        MonitoringSource s = sourcesById.get(id);
        if (s == null || !s.tenantId().equals(tenantId)) return false;
        sourcesById.remove(id);
        healthBySourceId.remove(id);
        return true;
    }

    @Override
    public SourceHealth saveHealth(SourceHealth health) {
        healthBySourceId.put(health.sourceId(), health);
        return health;
    }

    @Override
    public Optional<SourceHealth> findHealth(String tenantId, String sourceId) {
        SourceHealth h = healthBySourceId.get(sourceId);
        return h != null && h.tenantId().equals(tenantId) ? Optional.of(h) : Optional.empty();
    }

    @Override
    public Map<HealthState, Long> countSourcesByHealth(String tenantId) {
        Map<HealthState, Long> counts = new LinkedHashMap<>();
        for (HealthState st : HealthState.values()) {
            counts.put(st, 0L);
        }
        for (MonitoringSource s : sourcesById.values()) {
            if (!s.tenantId().equals(tenantId)) continue;
            SourceHealth h = healthBySourceId.get(s.id());
            HealthState st = (h != null && h.tenantId().equals(tenantId)) ? h.state() : HealthState.UNKNOWN;
            counts.merge(st, 1L, Long::sum);
        }
        return counts;
    }

    @Override
    public RawNotification saveNotification(RawNotification notification) {
        notificationsById.put(notification.id(), notification);
        return notification;
    }

    @Override
    public Optional<RawNotification> findNotification(String tenantId, String id) {
        RawNotification n = notificationsById.get(id);
        return n != null && n.tenantId().equals(tenantId) ? Optional.of(n) : Optional.empty();
    }

    @Override
    public List<RawNotification> listNotifications(String tenantId, String sourceId, int limit) {
        return notificationsById.values().stream()
                .filter(n -> n.tenantId().equals(tenantId))
                .filter(n -> sourceId == null || sourceId.isBlank() || sourceId.equals(n.sourceId()))
                .sorted(Comparator.comparing(RawNotification::receivedAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    @Override
    public List<RawNotification> listNotificationsByStructureHash(String tenantId, String structureHash, int limit) {
        if (structureHash == null || structureHash.isBlank()) {
            return List.of();
        }
        String target = structureHash.trim();
        return notificationsById.values().stream()
                .filter(n -> n.tenantId().equals(tenantId) && target.equals(n.structureHash()))
                .sorted(Comparator.comparing(RawNotification::receivedAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    @Override
    public synchronized IngestionRejection saveRejection(IngestionRejection rejection) {
        rejections.add(rejection);
        return rejection;
    }

    @Override
    public synchronized List<IngestionRejection> listRejections(String tenantId, int limit) {
        return rejections.stream()
                .filter(r -> r.tenantId().equals(tenantId))
                .sorted(Comparator.comparing(IngestionRejection::receivedAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    @Override
    public synchronized long countRejections(String tenantId) {
        return rejections.stream().filter(r -> r.tenantId().equals(tenantId)).count();
    }

    @Override
    public void saveDetection(String tenantId, String notificationId, DetectionResult detection) {
        detectionsByNotifId.put(tenantId + ":" + notificationId, detection);
    }

    @Override
    public Optional<DetectionResult> findDetection(String tenantId, String notificationId) {
        return Optional.ofNullable(detectionsByNotifId.get(tenantId + ":" + notificationId));
    }

    @Override
    public Map<String, DetectionResult> findDetections(String tenantId, List<String> notificationIds) {
        if (notificationIds == null || notificationIds.isEmpty()) {
            return Map.of();
        }
        Map<String, DetectionResult> out = new LinkedHashMap<>();
        for (String id : notificationIds) {
            if (id == null || id.isBlank()) continue;
            DetectionResult det = detectionsByNotifId.get(tenantId + ":" + id);
            if (det != null) {
                out.put(id, det);
            }
        }
        return out;
    }

    @Override
    public Optional<AlertInstance> findAlertInstanceByCanonicalKey(String tenantId, String canonicalKey) {
        return instancesById.values().stream()
                .filter(i -> i.tenantId().equals(tenantId) && i.canonicalKey().equals(canonicalKey))
                .findFirst();
    }

    @Override
    public Optional<AlertInstance> findAlertInstanceById(String tenantId, String id) {
        AlertInstance i = instancesById.get(id);
        return i != null && i.tenantId().equals(tenantId) ? Optional.of(i) : Optional.empty();
    }

    @Override
    public synchronized AlertInstance saveAlertInstance(AlertInstance instance) {
        instancesById.put(instance.id(), instance);
        return instance;
    }

    @Override
    public List<AlertInstance> listAlertInstances(String tenantId, AlertStatus status, Severity severity,
                                                  String sourceKey, int limit) {
        return instancesById.values().stream()
                .filter(i -> i.tenantId().equals(tenantId))
                .filter(i -> status == null || i.status() == status)
                .filter(i -> severity == null || i.severityNormalized() == severity)
                .filter(i -> sourceKey == null || sourceKey.isBlank() || sourceKey.equals(i.sourceKey()))
                .sorted(Comparator.comparing(AlertInstance::lastObservedAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    @Override
    public synchronized AlertTransition saveTransition(AlertTransition transition) {
        transitionsByInstanceId.computeIfAbsent(transition.alertInstanceId(), ignored -> new ArrayList<>())
                .add(transition);
        return transition;
    }

    @Override
    public synchronized List<AlertTransition> listTransitions(String tenantId, String alertInstanceId) {
        List<AlertTransition> list = transitionsByInstanceId.getOrDefault(alertInstanceId, List.of());
        return list.stream()
                .filter(t -> t.tenantId().equals(tenantId))
                .sorted(Comparator.comparingLong(AlertTransition::instanceSeq))
                .toList();
    }

    @Override
    public synchronized AlertEvent saveEvent(AlertEvent event) {
        events.add(event);
        return event;
    }

    @Override
    public synchronized List<AlertEvent> listEvents(String tenantId, String sourceKey, int limit) {
        return events.stream()
                .filter(e -> e.tenantId().equals(tenantId))
                .filter(e -> sourceKey == null || sourceKey.isBlank()
                        || (e.source() != null && sourceKey.equals(e.source().sourceKey())))
                .sorted(Comparator.comparing(AlertEvent::occurredAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    @Override
    public QuarantineItem saveQuarantine(QuarantineItem item) {
        quarantineById.put(item.id(), item);
        return item;
    }

    @Override
    public Optional<QuarantineItem> findQuarantine(String tenantId, String id) {
        QuarantineItem item = quarantineById.get(id);
        return item != null && item.tenantId().equals(tenantId) ? Optional.of(item) : Optional.empty();
    }

    @Override
    public List<QuarantineItem> listQuarantine(String tenantId, QuarantineStatus status, QuarantineReason reason,
                                               int limit) {
        return quarantineById.values().stream()
                .filter(q -> q.tenantId().equals(tenantId))
                .filter(q -> status == null || q.status() == status)
                .filter(q -> reason == null || q.reason() == reason)
                .sorted(Comparator.comparing(QuarantineItem::createdAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    @Override
    public long countQuarantine(String tenantId, QuarantineStatus status) {
        return quarantineById.values().stream()
                .filter(q -> q.tenantId().equals(tenantId))
                .filter(q -> status == null || q.status() == status)
                .count();
    }

    @Override
    public List<UnknownFormatGroup> listUnknownFormatGroups(String tenantId) {
        Map<String, List<RawNotification>> grouped = new LinkedHashMap<>();
        notificationsById.values().stream()
                .filter(n -> n.tenantId().equals(tenantId)
                        && n.detectedFormat() == FormatType.UNKNOWN_JSON
                        && n.structureHash() != null)
                .sorted(Comparator.comparing(RawNotification::receivedAt))
                .forEach(n -> grouped.computeIfAbsent(n.structureHash(), ignored -> new ArrayList<>()).add(n));
        List<UnknownFormatGroup> out = new ArrayList<>();
        grouped.forEach((hash, items) -> {
            Set<String> sources = new LinkedHashSet<>();
            items.forEach(n -> sources.add(n.sourceKey()));
            out.add(new UnknownFormatGroup(
                    hash,
                    tenantId,
                    items.size(),
                    items.get(0).receivedAt(),
                    items.get(items.size() - 1).receivedAt(),
                    items.get(items.size() - 1).id(),
                    List.copyOf(sources)));
        });
        out.sort(Comparator.comparingLong(UnknownFormatGroup::count).reversed());
        return out;
    }

    @Override
    public synchronized AuditEntry appendAudit(String tenantId, String actor, String action, String targetType,
                                               String targetId, String reason, String details, Instant occurredAt) {
        List<AuditEntry> chain = auditByTenant.computeIfAbsent(tenantId, ignored -> new ArrayList<>());
        long seq = chain.isEmpty() ? 1L : chain.get(chain.size() - 1).seq() + 1L;
        String prevHash = chain.isEmpty() ? GENESIS_HASH : chain.get(chain.size() - 1).entryHash();
        String entryHash = computeAuditHash(seq, tenantId, actor, action, targetType, targetId, reason, details,
                occurredAt, prevHash);
        AuditEntry entry = new AuditEntry(seq, tenantId, actor, action, targetType, targetId, reason, details,
                occurredAt, prevHash, entryHash);
        chain.add(entry);
        return entry;
    }

    @Override
    public synchronized List<AuditEntry> listAudit(String tenantId, int limit) {
        List<AuditEntry> chain = auditByTenant.getOrDefault(tenantId, List.of());
        return chain.stream()
                .sorted(Comparator.comparingLong(AuditEntry::seq).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    // ── Lot 4 : Parseurs déclaratifs DSL & Shadow ──

    @Override
    public synchronized DeclarativeParserDefinition saveDeclarativeParser(DeclarativeParserDefinition def) {
        for (DeclarativeParserDefinition existing : declarativeParsersById.values()) {
            if (existing.id().equals(def.id())) continue;
            if (existing.tenantId().equals(def.tenantId())
                    && existing.parserId().equals(def.parserId())
                    && existing.parserVersion().equals(def.parserVersion())) {
                throw new IllegalArgumentException("Version de parseur déjà existante : "
                        + def.parserId() + "@" + def.parserVersion());
            }
        }
        declarativeParsersById.put(def.id(), def);
        return def;
    }

    @Override
    public Optional<DeclarativeParserDefinition> findDeclarativeParser(String tenantId, String id) {
        DeclarativeParserDefinition def = declarativeParsersById.get(id);
        return def != null && def.tenantId().equals(tenantId) ? Optional.of(def) : Optional.empty();
    }

    @Override
    public List<DeclarativeParserDefinition> listDeclarativeParsers(String tenantId, String parserId,
                                                                    ParserLifecycleState status) {
        return declarativeParsersById.values().stream()
                .filter(d -> d.tenantId().equals(tenantId))
                .filter(d -> parserId == null || parserId.isBlank() || d.parserId().equals(parserId))
                .filter(d -> status == null || d.status() == status)
                .sorted(Comparator.comparingInt(DeclarativeParserDefinition::priority)
                        .thenComparing(DeclarativeParserDefinition::parserId)
                        .thenComparing(DeclarativeParserDefinition::createdAt).reversed())
                .toList();
    }

    @Override
    public synchronized ParserShadowResult saveShadowResult(ParserShadowResult result) {
        shadowResults.add(result);
        return result;
    }

    @Override
    public synchronized List<ParserShadowResult> listShadowResults(String tenantId, String parserId, int limit) {
        return shadowResults.stream()
                .filter(r -> r.tenantId().equals(tenantId))
                .filter(r -> parserId == null || parserId.isBlank() || r.parserId().equals(parserId))
                .sorted(Comparator.comparing(ParserShadowResult::observedAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    // ── Lot 4 : Outbox shardée à baux ──

    @Override
    public OutboxRecord saveOutbox(OutboxRecord record) {
        outboxById.put(record.id(), record);
        return record;
    }

    @Override
    public synchronized List<OutboxRecord> leaseOutboxBatch(int shard, String workerId, Instant now,
                                                            Instant leaseUntil, int limit) {
        List<OutboxRecord> eligible = outboxById.values().stream()
                .filter(r -> r.shard() == shard)
                .filter(r -> (r.status() == OutboxStatus.PENDING && !r.nextAttemptAt().isAfter(now))
                        || (r.status() == OutboxStatus.LEASED && r.leasedUntil() != null
                                && r.leasedUntil().isBefore(now)))
                .sorted(Comparator.comparing(OutboxRecord::createdAt))
                .limit(Math.max(1, limit))
                .toList();
        List<OutboxRecord> leased = new ArrayList<>(eligible.size());
        for (OutboxRecord r : eligible) {
            OutboxRecord next = new OutboxRecord(
                    r.id(), r.tenantId(), r.shard(), r.partitionKey(), r.topic(), r.eventId(),
                    r.payloadJson(), OutboxStatus.LEASED, workerId, leaseUntil, r.attempts() + 1,
                    r.nextAttemptAt(), r.lastError(), r.createdAt(), r.publishedAt());
            outboxById.put(r.id(), next);
            leased.add(next);
        }
        return leased;
    }

    @Override
    public synchronized void markOutboxPublished(String id, Instant publishedAt) {
        OutboxRecord r = outboxById.get(id);
        if (r == null) return;
        outboxById.put(id, new OutboxRecord(
                r.id(), r.tenantId(), r.shard(), r.partitionKey(), r.topic(), r.eventId(),
                r.payloadJson(), OutboxStatus.PUBLISHED, r.leasedBy(), null, r.attempts(),
                r.nextAttemptAt(), null, r.createdAt(), publishedAt));
    }

    @Override
    public synchronized void rescheduleOutbox(String id, OutboxStatus nextStatus, Instant nextAttemptAt,
                                              String lastError) {
        OutboxRecord r = outboxById.get(id);
        if (r == null) return;
        outboxById.put(id, new OutboxRecord(
                r.id(), r.tenantId(), r.shard(), r.partitionKey(), r.topic(), r.eventId(),
                r.payloadJson(), nextStatus, null, null, r.attempts(),
                nextAttemptAt, lastError, r.createdAt(), r.publishedAt()));
    }

    @Override
    public long countOutboxPending(String tenantId) {
        return outboxById.values().stream()
                .filter(r -> r.tenantId().equals(tenantId))
                .filter(r -> r.status() == OutboxStatus.PENDING || r.status() == OutboxStatus.LEASED)
                .count();
    }

    @Override
    public Optional<Instant> oldestOutboxPendingCreatedAt(String tenantId) {
        return outboxById.values().stream()
                .filter(r -> r.tenantId().equals(tenantId))
                .filter(r -> r.status() == OutboxStatus.PENDING || r.status() == OutboxStatus.LEASED)
                .map(OutboxRecord::createdAt)
                .min(Comparator.naturalOrder());
    }

    @Override
    public List<OutboxRecord> listOutbox(String tenantId, OutboxStatus status, int limit) {
        return outboxById.values().stream()
                .filter(r -> r.tenantId().equals(tenantId))
                .filter(r -> status == null || r.status() == status)
                .sorted(Comparator.comparing(OutboxRecord::createdAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    // ── Lot 4 : Jobs de replay bornés ──

    @Override
    public ReplayJob saveReplayJob(ReplayJob job) {
        replayJobsById.put(job.id(), job);
        return job;
    }

    @Override
    public Optional<ReplayJob> findReplayJob(String tenantId, String jobId) {
        ReplayJob job = replayJobsById.get(jobId);
        return job != null && job.tenantId().equals(tenantId) ? Optional.of(job) : Optional.empty();
    }

    @Override
    public List<ReplayJob> listReplayJobs(String tenantId, int limit) {
        return replayJobsById.values().stream()
                .filter(j -> j.tenantId().equals(tenantId))
                .sorted(Comparator.comparing(ReplayJob::createdAt).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }

    @Override
    public boolean hasActiveApplyReplay(String tenantId) {
        return replayJobsById.values().stream()
                .anyMatch(j -> j.tenantId().equals(tenantId)
                        && j.mode() == ReplayMode.APPLY
                        && (j.status() == ReplayJobStatus.PENDING || j.status() == ReplayJobStatus.RUNNING));
    }

    static String computeAuditHash(long seq, String tenantId, String actor, String action, String targetType,
                                   String targetId, String reason, String details, Instant occurredAt,
                                   String previousHash) {
        String canonical = seq + "|" + safe(tenantId) + "|" + safe(actor) + "|" + safe(action)
                + "|" + safe(targetType) + "|" + safe(targetId) + "|" + safe(reason) + "|" + safe(details)
                + "|" + occurredAt + "|" + previousHash;
        return AmisSecretStore.sha256Hex(canonical);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
