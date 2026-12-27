// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.AlertTransition;
import com.kex.agent.amis.AmisModels.AuditEntry;
import com.kex.agent.amis.AmisModels.DeclarativeParserDefinition;
import com.kex.agent.amis.AmisModels.DetectionResult;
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
import com.kex.agent.amis.AmisModels.Severity;
import com.kex.agent.amis.AmisModels.SourceHealth;
import com.kex.agent.amis.AmisModels.UnknownFormatGroup;

/**
 * Frontière de persistance du module AMIS (§3.2 / §11) : implémentée en mémoire par défaut
 * ({@link InMemoryAmisStore}) et sur PostgreSQL/H2 sous profil {@code shared-memory}
 * ({@link JdbcAmisStore}). Toute méthode de lecture porte explicitement {@code tenantId} afin de
 * garantir l'isolation inter-tenant.
 */
public interface AmisStore {

    // ── Sources & Santé ──
    MonitoringSource saveSource(MonitoringSource source);

    Optional<MonitoringSource> findSourceById(String tenantId, String id);

    Optional<MonitoringSource> findSourceByKey(String tenantId, String sourceKey);

    Optional<MonitoringSource> findSourceByWebhookEndpointId(String endpointId);

    List<MonitoringSource> listSources(String tenantId);

    boolean deleteSource(String tenantId, String id);

    SourceHealth saveHealth(SourceHealth health);

    Optional<SourceHealth> findHealth(String tenantId, String sourceId);

    /** Compte les sources d'un locataire regroupées par {@link HealthState} (zéro requête N+1). */
    Map<HealthState, Long> countSourcesByHealth(String tenantId);

    // ── Notifications brutes, rejets & détections ──
    RawNotification saveNotification(RawNotification notification);

    Optional<RawNotification> findNotification(String tenantId, String id);

    List<RawNotification> listNotifications(String tenantId, String sourceId, int limit);

    List<RawNotification> listNotificationsByStructureHash(String tenantId, String structureHash, int limit);

    IngestionRejection saveRejection(IngestionRejection rejection);

    List<IngestionRejection> listRejections(String tenantId, int limit);

    long countRejections(String tenantId);

    void saveDetection(String tenantId, String notificationId, DetectionResult detection);

    Optional<DetectionResult> findDetection(String tenantId, String notificationId);

    /** Lecture groupée des détections pour un lot d'identifiants de notifications (évite le N+1). */
    Map<String, DetectionResult> findDetections(String tenantId, List<String> notificationIds);

    // ── Alertes canoniques, instances & transitions ──
    Optional<AlertInstance> findAlertInstanceByCanonicalKey(String tenantId, String canonicalKey);

    Optional<AlertInstance> findAlertInstanceById(String tenantId, String id);

    AlertInstance saveAlertInstance(AlertInstance instance);

    List<AlertInstance> listAlertInstances(String tenantId, AlertStatus status, Severity severity,
                                           String sourceKey, int limit);

    AlertTransition saveTransition(AlertTransition transition);

    List<AlertTransition> listTransitions(String tenantId, String alertInstanceId);

    AlertEvent saveEvent(AlertEvent event);

    List<AlertEvent> listEvents(String tenantId, String sourceKey, int limit);

    // ── Quarantaine & Formats inconnus ──
    QuarantineItem saveQuarantine(QuarantineItem item);

    Optional<QuarantineItem> findQuarantine(String tenantId, String id);

    List<QuarantineItem> listQuarantine(String tenantId, QuarantineStatus status, QuarantineReason reason, int limit);

    long countQuarantine(String tenantId, QuarantineStatus status);

    List<UnknownFormatGroup> listUnknownFormatGroups(String tenantId);

    // ── Audit chaîné ──
    AuditEntry appendAudit(String tenantId, String actor, String action, String targetType, String targetId,
                           String reason, String details, Instant occurredAt);

    List<AuditEntry> listAudit(String tenantId, int limit);

    // ── Lot 4 : Parseurs déclaratifs DSL & Shadow ──
    DeclarativeParserDefinition saveDeclarativeParser(DeclarativeParserDefinition definition);

    Optional<DeclarativeParserDefinition> findDeclarativeParser(String tenantId, String id);

    List<DeclarativeParserDefinition> listDeclarativeParsers(String tenantId, String parserId,
                                                             ParserLifecycleState status);

    ParserShadowResult saveShadowResult(ParserShadowResult result);

    List<ParserShadowResult> listShadowResults(String tenantId, String parserId, int limit);

    // ── Lot 4 : Outbox shardée à baux ──
    OutboxRecord saveOutbox(OutboxRecord record);

    List<OutboxRecord> leaseOutboxBatch(int shard, String workerId, Instant now, Instant leaseUntil, int limit);

    void markOutboxPublished(String id, Instant publishedAt);

    void rescheduleOutbox(String id, OutboxStatus nextStatus, Instant nextAttemptAt, String lastError);

    long countOutboxPending(String tenantId);

    Optional<Instant> oldestOutboxPendingCreatedAt(String tenantId);

    List<OutboxRecord> listOutbox(String tenantId, OutboxStatus status, int limit);

    // ── Lot 4 : Jobs de replay bornés ──
    ReplayJob saveReplayJob(ReplayJob job);

    Optional<ReplayJob> findReplayJob(String tenantId, String jobId);

    List<ReplayJob> listReplayJobs(String tenantId, int limit);

    boolean hasActiveApplyReplay(String tenantId);
}
