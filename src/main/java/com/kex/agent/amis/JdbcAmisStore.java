// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.kex.agent.amis.AmisModels.NotificationStatus;
import com.kex.agent.amis.AmisModels.OutboxRecord;
import com.kex.agent.amis.AmisModels.OutboxStatus;
import com.kex.agent.amis.AmisModels.ParserLifecycleState;
import com.kex.agent.amis.AmisModels.ParserShadowResult;
import com.kex.agent.amis.AmisModels.QuarantineItem;
import com.kex.agent.amis.AmisModels.QuarantineReason;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.RawNotification;
import com.kex.agent.amis.AmisModels.RawStoragePolicy;
import com.kex.agent.amis.AmisModels.ReplayJob;
import com.kex.agent.amis.AmisModels.Severity;
import com.kex.agent.amis.AmisModels.SourceHealth;
import com.kex.agent.amis.AmisModels.UnknownFormatGroup;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Implémentation JDBC d'{@link AmisStore} adossée aux migrations {@code V23__amis_core.sql} et
 * {@code V24__amis_lot4_dsl_outbox_replay.sql} (profil {@code shared-memory} PostgreSQL et H2).
 */
public final class JdbcAmisStore implements AmisStore {

    private static final String GENESIS_HASH = "0".repeat(64);
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcAmisStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public MonitoringSource saveSource(MonitoringSource s) {
        String json = writeJson(s);
        int updated = jdbc.update(
                "UPDATE amis_monitoring_source SET source_key=?, name=?, type=?, base_url=?, "
                        + "webhook_endpoint_id=?, linked_prometheus_source_id=?, environment=?, site=?, "
                        + "enabled=?, raw_storage_policy=?, dedup_scope=?, config_json=?, updated_at=? "
                        + "WHERE id=? AND tenant_id=?",
                s.sourceKey(), s.name(), s.type().name(), s.baseUrl(), s.webhookEndpointId(),
                s.linkedPrometheusSourceId(), s.environment(), s.site(), s.enabled(),
                s.rawStoragePolicy().name(), s.dedupScope(), json, Timestamp.from(s.updatedAt()),
                s.id(), s.tenantId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO amis_monitoring_source (id, tenant_id, source_key, name, type, base_url, "
                            + "webhook_endpoint_id, linked_prometheus_source_id, environment, site, enabled, "
                            + "raw_storage_policy, dedup_scope, config_json, created_at, updated_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    s.id(), s.tenantId(), s.sourceKey(), s.name(), s.type().name(), s.baseUrl(),
                    s.webhookEndpointId(), s.linkedPrometheusSourceId(), s.environment(), s.site(),
                    s.enabled(), s.rawStoragePolicy().name(), s.dedupScope(), json,
                    Timestamp.from(s.createdAt()), Timestamp.from(s.updatedAt()));
        }
        return s;
    }

    @Override
    public Optional<MonitoringSource> findSourceById(String tenantId, String id) {
        List<MonitoringSource> rows = jdbc.query(
                "SELECT config_json FROM amis_monitoring_source WHERE tenant_id=? AND id=?",
                (rs, rowNum) -> readJson(rs.getString(1), MonitoringSource.class),
                tenantId, id);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<MonitoringSource> findSourceByKey(String tenantId, String sourceKey) {
        List<MonitoringSource> rows = jdbc.query(
                "SELECT config_json FROM amis_monitoring_source WHERE tenant_id=? AND source_key=?",
                (rs, rowNum) -> readJson(rs.getString(1), MonitoringSource.class),
                tenantId, sourceKey);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<MonitoringSource> findSourceByWebhookEndpointId(String endpointId) {
        if (endpointId == null || endpointId.isBlank()) return Optional.empty();
        List<MonitoringSource> rows = jdbc.query(
                "SELECT config_json FROM amis_monitoring_source WHERE webhook_endpoint_id=?",
                (rs, rowNum) -> readJson(rs.getString(1), MonitoringSource.class),
                endpointId);
        return rows.stream().findFirst();
    }

    @Override
    public List<MonitoringSource> listSources(String tenantId) {
        return jdbc.query(
                "SELECT config_json FROM amis_monitoring_source WHERE tenant_id=? ORDER BY source_key",
                (rs, rowNum) -> readJson(rs.getString(1), MonitoringSource.class),
                tenantId);
    }

    @Override
    public boolean deleteSource(String tenantId, String id) {
        jdbc.update("DELETE FROM amis_source_health WHERE tenant_id=? AND source_id=?", tenantId, id);
        return jdbc.update("DELETE FROM amis_monitoring_source WHERE tenant_id=? AND id=?", tenantId, id) > 0;
    }

    @Override
    public SourceHealth saveHealth(SourceHealth h) {
        int updated = jdbc.update(
                "UPDATE amis_source_health SET state=?, last_success_at=?, last_failure_at=?, "
                        + "last_latency_ms=?, consecutive_failures=?, error_category=?, last_watchdog_at=?, "
                        + "updated_at=? WHERE source_id=? AND tenant_id=?",
                h.state().name(), ts(h.lastSuccessAt()), ts(h.lastFailureAt()), h.lastLatencyMs(),
                h.consecutiveFailures(), h.errorCategory(), ts(h.lastWatchdogAt()), ts(h.updatedAt()),
                h.sourceId(), h.tenantId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO amis_source_health (source_id, tenant_id, state, last_success_at, "
                            + "last_failure_at, last_latency_ms, consecutive_failures, error_category, "
                            + "last_watchdog_at, updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    h.sourceId(), h.tenantId(), h.state().name(), ts(h.lastSuccessAt()),
                    ts(h.lastFailureAt()), h.lastLatencyMs(), h.consecutiveFailures(),
                    h.errorCategory(), ts(h.lastWatchdogAt()), ts(h.updatedAt()));
        }
        return h;
    }

    @Override
    public Optional<SourceHealth> findHealth(String tenantId, String sourceId) {
        List<SourceHealth> rows = jdbc.query(
                "SELECT source_id, tenant_id, state, last_success_at, last_failure_at, last_latency_ms, "
                        + "consecutive_failures, error_category, last_watchdog_at, updated_at "
                        + "FROM amis_source_health WHERE tenant_id=? AND source_id=?",
                (rs, rowNum) -> new SourceHealth(
                        rs.getString(1), rs.getString(2), HealthState.valueOf(rs.getString(3)),
                        inst(rs.getTimestamp(4)), inst(rs.getTimestamp(5)),
                        rs.getObject(6) == null ? null : rs.getLong(6),
                        rs.getInt(7), rs.getString(8), inst(rs.getTimestamp(9)),
                        inst(rs.getTimestamp(10))),
                tenantId, sourceId);
        return rows.stream().findFirst();
    }

    @Override
    public Map<HealthState, Long> countSourcesByHealth(String tenantId) {
        Map<HealthState, Long> counts = new LinkedHashMap<>();
        for (HealthState st : HealthState.values()) {
            counts.put(st, 0L);
        }
        jdbc.query(
                "SELECT COALESCE(h.state, 'UNKNOWN'), COUNT(*) "
                        + "FROM amis_monitoring_source s "
                        + "LEFT JOIN amis_source_health h ON h.source_id = s.id AND h.tenant_id = s.tenant_id "
                        + "WHERE s.tenant_id=? "
                        + "GROUP BY COALESCE(h.state, 'UNKNOWN')",
                rs -> {
                    HealthState st = HealthState.valueOf(rs.getString(1));
                    counts.put(st, rs.getLong(2));
                },
                tenantId);
        return counts;
    }

    @Override
    public RawNotification saveNotification(RawNotification n) {
        String scrubbedJson = writeJson(n.scrubbedFields());
        String fmt = n.detectedFormat() == null ? null : n.detectedFormat().name();
        int updated = jdbc.update(
                "UPDATE amis_raw_notification SET status=?, detected_format=?, structure_hash=?, "
                        + "overflow_count=? WHERE id=? AND tenant_id=?",
                n.status().name(), fmt, n.structureHash(), n.overflowCount(), n.id(), n.tenantId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO amis_raw_notification (id, tenant_id, source_id, source_key, received_at, "
                            + "content_type, size_bytes, sha256_raw, storage_policy, stored_payload, "
                            + "scrubbed_fields_json, truncated_by_sender, overflow_count, status, "
                            + "detected_format, structure_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    n.id(), n.tenantId(), n.sourceId(), n.sourceKey(), ts(n.receivedAt()),
                    n.contentType(), n.sizeBytes(), n.sha256Raw(), n.storagePolicy().name(),
                    n.storedPayload(), scrubbedJson, n.truncatedBySender(), n.overflowCount(),
                    n.status().name(), fmt, n.structureHash());
        }
        return n;
    }

    @Override
    public Optional<RawNotification> findNotification(String tenantId, String id) {
        List<RawNotification> rows = jdbc.query(
                "SELECT id, tenant_id, source_id, source_key, received_at, content_type, size_bytes, "
                        + "sha256_raw, storage_policy, stored_payload, scrubbed_fields_json, "
                        + "truncated_by_sender, overflow_count, status, detected_format, structure_hash "
                        + "FROM amis_raw_notification WHERE tenant_id=? AND id=?",
                (rs, rowNum) -> mapNotification(rs),
                tenantId, id);
        return rows.stream().findFirst();
    }

    @Override
    public List<RawNotification> listNotifications(String tenantId, String sourceId, int limit) {
        if (sourceId != null && !sourceId.isBlank()) {
            return jdbc.query(
                    "SELECT id, tenant_id, source_id, source_key, received_at, content_type, size_bytes, "
                            + "sha256_raw, storage_policy, stored_payload, scrubbed_fields_json, "
                            + "truncated_by_sender, overflow_count, status, detected_format, structure_hash "
                            + "FROM amis_raw_notification WHERE tenant_id=? AND source_id=? "
                            + "ORDER BY received_at DESC LIMIT ?",
                    (rs, rowNum) -> mapNotification(rs),
                    tenantId, sourceId, Math.max(1, limit));
        }
        return jdbc.query(
                "SELECT id, tenant_id, source_id, source_key, received_at, content_type, size_bytes, "
                        + "sha256_raw, storage_policy, stored_payload, scrubbed_fields_json, "
                        + "truncated_by_sender, overflow_count, status, detected_format, structure_hash "
                        + "FROM amis_raw_notification WHERE tenant_id=? ORDER BY received_at DESC LIMIT ?",
                (rs, rowNum) -> mapNotification(rs),
                tenantId, Math.max(1, limit));
    }

    @Override
    public List<RawNotification> listNotificationsByStructureHash(String tenantId, String structureHash, int limit) {
        if (structureHash == null || structureHash.isBlank()) {
            return List.of();
        }
        return jdbc.query(
                "SELECT id, tenant_id, source_id, source_key, received_at, content_type, size_bytes, "
                        + "sha256_raw, storage_policy, stored_payload, scrubbed_fields_json, "
                        + "truncated_by_sender, overflow_count, status, detected_format, structure_hash "
                        + "FROM amis_raw_notification WHERE tenant_id=? AND structure_hash=? "
                        + "ORDER BY received_at DESC LIMIT ?",
                (rs, rowNum) -> mapNotification(rs),
                tenantId, structureHash.trim(), Math.max(1, limit));
    }

    @Override
    public IngestionRejection saveRejection(IngestionRejection r) {
        jdbc.update(
                "INSERT INTO amis_ingestion_rejection (id, tenant_id, source_id, received_at, reason, "
                        + "http_status, size_bytes, sha256_raw, remote_addr_hash) VALUES (?,?,?,?,?,?,?,?,?)",
                r.id(), r.tenantId(), r.sourceId(), ts(r.receivedAt()), r.reason(), r.httpStatus(),
                r.sizeBytes(), r.sha256Raw(), r.remoteAddrHash());
        return r;
    }

    @Override
    public List<IngestionRejection> listRejections(String tenantId, int limit) {
        return jdbc.query(
                "SELECT id, tenant_id, source_id, received_at, reason, http_status, size_bytes, "
                        + "sha256_raw, remote_addr_hash FROM amis_ingestion_rejection WHERE tenant_id=? "
                        + "ORDER BY received_at DESC LIMIT ?",
                (rs, rowNum) -> new IngestionRejection(
                        rs.getString(1), rs.getString(2), rs.getString(3), inst(rs.getTimestamp(4)),
                        rs.getString(5), rs.getInt(6), rs.getInt(7), rs.getString(8), rs.getString(9)),
                tenantId, Math.max(1, limit));
    }

    @Override
    public long countRejections(String tenantId) {
        Long c = jdbc.queryForObject(
                "SELECT COUNT(*) FROM amis_ingestion_rejection WHERE tenant_id=?",
                Long.class, tenantId);
        return c == null ? 0L : c;
    }

    @Override
    public void saveDetection(String tenantId, String notificationId, DetectionResult detection) {
        String json = writeJson(detection);
        int updated = jdbc.update(
                "UPDATE amis_payload_detection SET format=?, structure_hash=?, detection_json=? "
                        + "WHERE raw_notification_id=? AND tenant_id=?",
                detection.format().name(), detection.structureHash(), json, notificationId, tenantId);
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO amis_payload_detection (raw_notification_id, tenant_id, format, "
                            + "structure_hash, detection_json) VALUES (?,?,?,?,?)",
                    notificationId, tenantId, detection.format().name(), detection.structureHash(), json);
        }
    }

    @Override
    public Optional<DetectionResult> findDetection(String tenantId, String notificationId) {
        List<DetectionResult> rows = jdbc.query(
                "SELECT detection_json FROM amis_payload_detection WHERE tenant_id=? AND raw_notification_id=?",
                (rs, rowNum) -> readJson(rs.getString(1), DetectionResult.class),
                tenantId, notificationId);
        return rows.stream().findFirst();
    }

    @Override
    public Map<String, DetectionResult> findDetections(String tenantId, List<String> notificationIds) {
        if (notificationIds == null || notificationIds.isEmpty()) {
            return Map.of();
        }
        List<String> uniqueIds = notificationIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (uniqueIds.isEmpty()) {
            return Map.of();
        }
        StringBuilder placeholders = new StringBuilder();
        List<Object> params = new ArrayList<>(uniqueIds.size() + 1);
        params.add(tenantId);
        for (int i = 0; i < uniqueIds.size(); i++) {
            if (i > 0) placeholders.append(',');
            placeholders.append('?');
            params.add(uniqueIds.get(i));
        }
        Map<String, DetectionResult> out = new LinkedHashMap<>();
        jdbc.query(
                "SELECT raw_notification_id, detection_json FROM amis_payload_detection "
                        + "WHERE tenant_id=? AND raw_notification_id IN (" + placeholders + ")",
                rs -> {
                    out.put(rs.getString(1), readJson(rs.getString(2), DetectionResult.class));
                },
                params.toArray());
        return out;
    }

    @Override
    public Optional<AlertInstance> findAlertInstanceByCanonicalKey(String tenantId, String canonicalKey) {
        List<AlertInstance> rows = jdbc.query(
                "SELECT instance_json FROM amis_alert_instance WHERE tenant_id=? AND canonical_key=?",
                (rs, rowNum) -> readJson(rs.getString(1), AlertInstance.class),
                tenantId, canonicalKey);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<AlertInstance> findAlertInstanceById(String tenantId, String id) {
        List<AlertInstance> rows = jdbc.query(
                "SELECT instance_json FROM amis_alert_instance WHERE tenant_id=? AND id=?",
                (rs, rowNum) -> readJson(rs.getString(1), AlertInstance.class),
                tenantId, id);
        return rows.stream().findFirst();
    }

    @Override
    public AlertInstance saveAlertInstance(AlertInstance i) {
        String json = writeJson(i);
        int updated = jdbc.update(
                "UPDATE amis_alert_instance SET cycle_id=?, instance_seq=?, status=?, "
                        + "severity_normalized=?, instance_json=?, last_observed_at=? "
                        + "WHERE id=? AND tenant_id=?",
                i.cycleId(), i.instanceSeq(), i.status().name(), i.severityNormalized().name(),
                json, ts(i.lastObservedAt()), i.id(), i.tenantId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO amis_alert_instance (id, tenant_id, canonical_key, source_id, source_key, "
                            + "alert_name, cycle_id, instance_seq, status, severity_normalized, "
                            + "instance_json, last_observed_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    i.id(), i.tenantId(), i.canonicalKey(), i.sourceId(), i.sourceKey(), i.alertName(),
                    i.cycleId(), i.instanceSeq(), i.status().name(), i.severityNormalized().name(),
                    json, ts(i.lastObservedAt()));
        }
        return i;
    }

    @Override
    public List<AlertInstance> listAlertInstances(String tenantId, AlertStatus status, Severity severity,
                                                  String sourceKey, int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT instance_json FROM amis_alert_instance WHERE tenant_id=?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (status != null) {
            sql.append(" AND status=?");
            params.add(status.name());
        }
        if (severity != null) {
            sql.append(" AND severity_normalized=?");
            params.add(severity.name());
        }
        if (sourceKey != null && !sourceKey.isBlank()) {
            sql.append(" AND source_key=?");
            params.add(sourceKey);
        }
        sql.append(" ORDER BY last_observed_at DESC LIMIT ?");
        params.add(Math.max(1, limit));
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> readJson(rs.getString(1), AlertInstance.class),
                params.toArray());
    }

    @Override
    public AlertTransition saveTransition(AlertTransition t) {
        jdbc.update(
                "INSERT INTO amis_alert_instance_history (id, alert_instance_id, tenant_id, instance_seq, "
                        + "cycle_id, previous_status, next_status, event_id, reason, transitioned_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?)",
                t.id(), t.alertInstanceId(), t.tenantId(), t.instanceSeq(), t.cycleId(),
                t.previousStatus() == null ? null : t.previousStatus().name(),
                t.nextStatus().name(), t.eventId(), t.reason(), ts(t.transitionedAt()));
        return t;
    }

    @Override
    public List<AlertTransition> listTransitions(String tenantId, String alertInstanceId) {
        return jdbc.query(
                "SELECT id, alert_instance_id, tenant_id, instance_seq, cycle_id, previous_status, "
                        + "next_status, event_id, reason, transitioned_at FROM amis_alert_instance_history "
                        + "WHERE tenant_id=? AND alert_instance_id=? ORDER BY instance_seq ASC",
                (rs, rowNum) -> new AlertTransition(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                        rs.getString(6) == null ? null : AlertStatus.valueOf(rs.getString(6)),
                        AlertStatus.valueOf(rs.getString(7)), rs.getString(8), rs.getString(9),
                        inst(rs.getTimestamp(10))),
                tenantId, alertInstanceId);
    }

    @Override
    public AlertEvent saveEvent(AlertEvent e) {
        jdbc.update(
                "INSERT INTO amis_alert_event (event_id, tenant_id, source_key, occurred_at, event_json) "
                        + "VALUES (?,?,?,?,?)",
                e.eventId(), e.tenantId(), e.source().sourceKey(), ts(e.occurredAt()), writeJson(e));
        return e;
    }

    @Override
    public List<AlertEvent> listEvents(String tenantId, String sourceKey, int limit) {
        if (sourceKey != null && !sourceKey.isBlank()) {
            return jdbc.query(
                    "SELECT event_json FROM amis_alert_event WHERE tenant_id=? AND source_key=? "
                            + "ORDER BY occurred_at DESC LIMIT ?",
                    (rs, rowNum) -> readJson(rs.getString(1), AlertEvent.class),
                    tenantId, sourceKey, Math.max(1, limit));
        }
        return jdbc.query(
                "SELECT event_json FROM amis_alert_event WHERE tenant_id=? ORDER BY occurred_at DESC LIMIT ?",
                (rs, rowNum) -> readJson(rs.getString(1), AlertEvent.class),
                tenantId, Math.max(1, limit));
    }

    @Override
    public QuarantineItem saveQuarantine(QuarantineItem item) {
        String json = writeJson(item);
        int updated = jdbc.update(
                "UPDATE amis_quarantine_item SET status=?, item_json=? WHERE id=? AND tenant_id=?",
                item.status().name(), json, item.id(), item.tenantId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO amis_quarantine_item (id, tenant_id, source_id, source_key, "
                            + "raw_notification_id, reason, status, structure_hash, item_json, created_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?)",
                    item.id(), item.tenantId(), item.sourceId(), item.sourceKey(),
                    item.rawNotificationId(), item.reason().name(), item.status().name(),
                    item.structureHash(), json, ts(item.createdAt()));
        }
        return item;
    }

    @Override
    public Optional<QuarantineItem> findQuarantine(String tenantId, String id) {
        List<QuarantineItem> rows = jdbc.query(
                "SELECT item_json FROM amis_quarantine_item WHERE tenant_id=? AND id=?",
                (rs, rowNum) -> readJson(rs.getString(1), QuarantineItem.class),
                tenantId, id);
        return rows.stream().findFirst();
    }

    @Override
    public List<QuarantineItem> listQuarantine(String tenantId, QuarantineStatus status, QuarantineReason reason,
                                               int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT item_json FROM amis_quarantine_item WHERE tenant_id=?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (status != null) {
            sql.append(" AND status=?");
            params.add(status.name());
        }
        if (reason != null) {
            sql.append(" AND reason=?");
            params.add(reason.name());
        }
        sql.append(" ORDER BY created_at DESC LIMIT ?");
        params.add(Math.max(1, limit));
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> readJson(rs.getString(1), QuarantineItem.class),
                params.toArray());
    }

    @Override
    public long countQuarantine(String tenantId, QuarantineStatus status) {
        Long c = status == null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM amis_quarantine_item WHERE tenant_id=?",
                        Long.class, tenantId)
                : jdbc.queryForObject("SELECT COUNT(*) FROM amis_quarantine_item WHERE tenant_id=? AND status=?",
                        Long.class, tenantId, status.name());
        return c == null ? 0L : c;
    }

    @Override
    public List<UnknownFormatGroup> listUnknownFormatGroups(String tenantId) {
        List<RawNotification> unknown = jdbc.query(
                "SELECT id, tenant_id, source_id, source_key, received_at, content_type, size_bytes, "
                        + "sha256_raw, storage_policy, stored_payload, scrubbed_fields_json, "
                        + "truncated_by_sender, overflow_count, status, detected_format, structure_hash "
                        + "FROM amis_raw_notification WHERE tenant_id=? AND detected_format='UNKNOWN_JSON' "
                        + "AND structure_hash IS NOT NULL ORDER BY received_at ASC",
                (rs, rowNum) -> mapNotification(rs),
                tenantId);
        Map<String, List<RawNotification>> grouped = new LinkedHashMap<>();
        unknown.forEach(n -> grouped.computeIfAbsent(n.structureHash(), ignored -> new ArrayList<>()).add(n));
        List<UnknownFormatGroup> out = new ArrayList<>();
        grouped.forEach((hash, items) -> {
            Set<String> sources = new LinkedHashSet<>();
            items.forEach(n -> sources.add(n.sourceKey()));
            out.add(new UnknownFormatGroup(hash, tenantId, items.size(),
                    items.get(0).receivedAt(), items.get(items.size() - 1).receivedAt(),
                    items.get(items.size() - 1).id(), List.copyOf(sources)));
        });
        out.sort((a, b) -> Long.compare(b.count(), a.count()));
        return out;
    }

    @Override
    public synchronized AuditEntry appendAudit(String tenantId, String actor, String action, String targetType,
                                               String targetId, String reason, String details, Instant occurredAt) {
        List<AuditEntry> head = jdbc.query(
                "SELECT seq, entry_hash FROM amis_audit_entry WHERE tenant_id=? ORDER BY seq DESC LIMIT 1",
                (rs, rowNum) -> new AuditEntry(rs.getLong(1), tenantId, "", "", "", "", null, null,
                        occurredAt, "", rs.getString(2)),
                tenantId);
        long seq = head.isEmpty() ? 1L : head.get(0).seq() + 1L;
        String prevHash = head.isEmpty() ? GENESIS_HASH : head.get(0).entryHash();
        String entryHash = InMemoryAmisStore.computeAuditHash(seq, tenantId, actor, action, targetType, targetId,
                reason, details, occurredAt, prevHash);
        jdbc.update(
                "INSERT INTO amis_audit_entry (tenant_id, seq, actor, action, target_type, target_id, "
                        + "reason, details, occurred_at, previous_hash, entry_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                tenantId, seq, actor, action, targetType, targetId, reason, details, ts(occurredAt),
                prevHash, entryHash);
        return new AuditEntry(seq, tenantId, actor, action, targetType, targetId, reason, details,
                occurredAt, prevHash, entryHash);
    }

    @Override
    public List<AuditEntry> listAudit(String tenantId, int limit) {
        return jdbc.query(
                "SELECT seq, tenant_id, actor, action, target_type, target_id, reason, details, "
                        + "occurred_at, previous_hash, entry_hash FROM amis_audit_entry WHERE tenant_id=? "
                        + "ORDER BY seq DESC LIMIT ?",
                (rs, rowNum) -> new AuditEntry(
                        rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                        inst(rs.getTimestamp(9)), rs.getString(10), rs.getString(11)),
                tenantId, Math.max(1, limit));
    }

    // ── Lot 4 : Parseurs déclaratifs DSL & Shadow ──

    @Override
    public DeclarativeParserDefinition saveDeclarativeParser(DeclarativeParserDefinition d) {
        String json = writeJson(d);
        int updated = jdbc.update(
                "UPDATE amis_declarative_parser SET status=?, priority=?, promoted_by=?, "
                        + "definition_json=?, updated_at=? WHERE id=? AND tenant_id=?",
                d.status().name(), d.priority(), d.promotedBy(), json, ts(d.updatedAt()),
                d.id(), d.tenantId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO amis_declarative_parser (id, tenant_id, parser_id, parser_version, status, "
                            + "priority, created_by, promoted_by, definition_json, created_at, updated_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    d.id(), d.tenantId(), d.parserId(), d.parserVersion(), d.status().name(),
                    d.priority(), d.createdBy(), d.promotedBy(), json, ts(d.createdAt()), ts(d.updatedAt()));
        }
        return d;
    }

    @Override
    public Optional<DeclarativeParserDefinition> findDeclarativeParser(String tenantId, String id) {
        List<DeclarativeParserDefinition> rows = jdbc.query(
                "SELECT definition_json FROM amis_declarative_parser WHERE tenant_id=? AND id=?",
                (rs, rowNum) -> readJson(rs.getString(1), DeclarativeParserDefinition.class),
                tenantId, id);
        return rows.stream().findFirst();
    }

    @Override
    public List<DeclarativeParserDefinition> listDeclarativeParsers(String tenantId, String parserId,
                                                                    ParserLifecycleState status) {
        StringBuilder sql = new StringBuilder(
                "SELECT definition_json FROM amis_declarative_parser WHERE tenant_id=?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        if (parserId != null && !parserId.isBlank()) {
            sql.append(" AND parser_id=?");
            params.add(parserId);
        }
        if (status != null) {
            sql.append(" AND status=?");
            params.add(status.name());
        }
        sql.append(" ORDER BY priority ASC, parser_id ASC, created_at DESC");
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> readJson(rs.getString(1), DeclarativeParserDefinition.class),
                params.toArray());
    }

    @Override
    public ParserShadowResult saveShadowResult(ParserShadowResult r) {
        jdbc.update(
                "INSERT INTO amis_parser_shadow_result (id, tenant_id, parser_id, parser_version, "
                        + "raw_notification_id, matched, active_count, shadow_count, divergence_summary, observed_at) "
                        + "VALUES (?,?,?,?,?,?,?,?,?,?)",
                r.id(), r.tenantId(), r.parserId(), r.parserVersion(), r.rawNotificationId(),
                r.matched(), r.activeCount(), r.shadowCount(), r.divergenceSummary(), ts(r.observedAt()));
        return r;
    }

    @Override
    public List<ParserShadowResult> listShadowResults(String tenantId, String parserId, int limit) {
        if (parserId != null && !parserId.isBlank()) {
            return jdbc.query(
                    "SELECT id, tenant_id, parser_id, parser_version, raw_notification_id, matched, "
                            + "active_count, shadow_count, divergence_summary, observed_at "
                            + "FROM amis_parser_shadow_result WHERE tenant_id=? AND parser_id=? "
                            + "ORDER BY observed_at DESC LIMIT ?",
                    (rs, rowNum) -> new ParserShadowResult(
                            rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getBoolean(6), rs.getInt(7), rs.getInt(8),
                            rs.getString(9), inst(rs.getTimestamp(10))),
                    tenantId, parserId, Math.max(1, limit));
        }
        return jdbc.query(
                "SELECT id, tenant_id, parser_id, parser_version, raw_notification_id, matched, "
                        + "active_count, shadow_count, divergence_summary, observed_at "
                        + "FROM amis_parser_shadow_result WHERE tenant_id=? ORDER BY observed_at DESC LIMIT ?",
                (rs, rowNum) -> new ParserShadowResult(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBoolean(6), rs.getInt(7), rs.getInt(8),
                        rs.getString(9), inst(rs.getTimestamp(10))),
                tenantId, Math.max(1, limit));
    }

    // ── Lot 4 : Outbox shardée à baux (portable H2 + PostgreSQL par CAS conditionnel) ──

    @Override
    public OutboxRecord saveOutbox(OutboxRecord r) {
        jdbc.update(
                "INSERT INTO amis_outbox_event (id, tenant_id, shard, partition_key, topic, event_id, "
                        + "payload_json, status, leased_by, leased_until, attempts, next_attempt_at, "
                        + "last_error, created_at, published_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                r.id(), r.tenantId(), r.shard(), r.partitionKey(), r.topic(), r.eventId(),
                r.payloadJson(), r.status().name(), r.leasedBy(), ts(r.leasedUntil()), r.attempts(),
                ts(r.nextAttemptAt()), r.lastError(), ts(r.createdAt()), ts(r.publishedAt()));
        return r;
    }

    @Override
    public List<OutboxRecord> leaseOutboxBatch(int shard, String workerId, Instant now,
                                               Instant leaseUntil, int limit) {
        Timestamp nowTs = ts(now);
        Timestamp leaseTs = ts(leaseUntil);
        List<OutboxRecord> candidates = jdbc.query(
                "SELECT id, tenant_id, shard, partition_key, topic, event_id, payload_json, status, "
                        + "leased_by, leased_until, attempts, next_attempt_at, last_error, created_at, published_at "
                        + "FROM amis_outbox_event WHERE shard=? "
                        + "AND ((status='PENDING' AND next_attempt_at <= ?) "
                        + "  OR (status='LEASED' AND leased_until < ?)) "
                        + "ORDER BY created_at ASC LIMIT ?",
                (rs, rowNum) -> mapOutbox(rs),
                shard, nowTs, nowTs, Math.max(1, limit));
        List<OutboxRecord> leased = new ArrayList<>();
        for (OutboxRecord c : candidates) {
            int updated = jdbc.update(
                    "UPDATE amis_outbox_event SET status='LEASED', leased_by=?, leased_until=?, "
                            + "attempts=attempts+1 WHERE id=? "
                            + "AND ((status='PENDING' AND next_attempt_at <= ?) "
                            + "  OR (status='LEASED' AND leased_until < ?))",
                    workerId, leaseTs, c.id(), nowTs, nowTs);
            if (updated == 1) {
                leased.add(new OutboxRecord(
                        c.id(), c.tenantId(), c.shard(), c.partitionKey(), c.topic(), c.eventId(),
                        c.payloadJson(), OutboxStatus.LEASED, workerId, leaseUntil, c.attempts() + 1,
                        c.nextAttemptAt(), c.lastError(), c.createdAt(), c.publishedAt()));
            }
        }
        return leased;
    }

    @Override
    public void markOutboxPublished(String id, Instant publishedAt) {
        jdbc.update(
                "UPDATE amis_outbox_event SET status='PUBLISHED', leased_until=NULL, last_error=NULL, "
                        + "published_at=? WHERE id=?",
                ts(publishedAt), id);
    }

    @Override
    public void rescheduleOutbox(String id, OutboxStatus nextStatus, Instant nextAttemptAt, String lastError) {
        jdbc.update(
                "UPDATE amis_outbox_event SET status=?, leased_by=NULL, leased_until=NULL, "
                        + "next_attempt_at=?, last_error=? WHERE id=?",
                nextStatus.name(), ts(nextAttemptAt), lastError, id);
    }

    @Override
    public long countOutboxPending(String tenantId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM amis_outbox_event WHERE tenant_id=? AND status IN ('PENDING','LEASED')",
                Long.class, tenantId);
        return count == null ? 0L : count;
    }

    @Override
    public Optional<Instant> oldestOutboxPendingCreatedAt(String tenantId) {
        List<Timestamp> rows = jdbc.query(
                "SELECT MIN(created_at) FROM amis_outbox_event WHERE tenant_id=? AND status IN ('PENDING','LEASED')",
                (rs, rowNum) -> rs.getTimestamp(1),
                tenantId);
        if (rows.isEmpty() || rows.get(0) == null) return Optional.empty();
        return Optional.of(rows.get(0).toInstant());
    }

    @Override
    public List<OutboxRecord> listOutbox(String tenantId, OutboxStatus status, int limit) {
        if (status != null) {
            return jdbc.query(
                    "SELECT id, tenant_id, shard, partition_key, topic, event_id, payload_json, status, "
                            + "leased_by, leased_until, attempts, next_attempt_at, last_error, created_at, published_at "
                            + "FROM amis_outbox_event WHERE tenant_id=? AND status=? ORDER BY created_at DESC LIMIT ?",
                    (rs, rowNum) -> mapOutbox(rs),
                    tenantId, status.name(), Math.max(1, limit));
        }
        return jdbc.query(
                "SELECT id, tenant_id, shard, partition_key, topic, event_id, payload_json, status, "
                        + "leased_by, leased_until, attempts, next_attempt_at, last_error, created_at, published_at "
                        + "FROM amis_outbox_event WHERE tenant_id=? ORDER BY created_at DESC LIMIT ?",
                (rs, rowNum) -> mapOutbox(rs),
                tenantId, Math.max(1, limit));
    }

    // ── Lot 4 : Jobs de replay bornés ──

    @Override
    public ReplayJob saveReplayJob(ReplayJob j) {
        String json = writeJson(j);
        int updated = jdbc.update(
                "UPDATE amis_replay_job SET status=?, processed=?, succeeded=?, failed=?, skipped=?, "
                        + "updated_at=?, finished_at=?, job_json=? WHERE id=? AND tenant_id=?",
                j.status().name(), j.processed(), j.succeeded(), j.failed(), j.skipped(),
                ts(j.updatedAt()), ts(j.finishedAt()), json, j.id(), j.tenantId());
        if (updated == 0) {
            jdbc.update(
                    "INSERT INTO amis_replay_job (id, tenant_id, status, mode, source_id, structure_hash, "
                            + "parser_id, parser_version, reason, max_items, processed, succeeded, failed, "
                            + "skipped, created_by, created_at, updated_at, finished_at, job_json) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    j.id(), j.tenantId(), j.status().name(), j.mode().name(), j.sourceId(),
                    j.structureHash(), j.parserId(), j.parserVersion(), j.reason(), j.maxItems(),
                    j.processed(), j.succeeded(), j.failed(), j.skipped(), j.createdBy(),
                    ts(j.createdAt()), ts(j.updatedAt()), ts(j.finishedAt()), json);
        }
        return j;
    }

    @Override
    public Optional<ReplayJob> findReplayJob(String tenantId, String jobId) {
        List<ReplayJob> rows = jdbc.query(
                "SELECT job_json FROM amis_replay_job WHERE tenant_id=? AND id=?",
                (rs, rowNum) -> readJson(rs.getString(1), ReplayJob.class),
                tenantId, jobId);
        return rows.stream().findFirst();
    }

    @Override
    public List<ReplayJob> listReplayJobs(String tenantId, int limit) {
        return jdbc.query(
                "SELECT job_json FROM amis_replay_job WHERE tenant_id=? ORDER BY created_at DESC LIMIT ?",
                (rs, rowNum) -> readJson(rs.getString(1), ReplayJob.class),
                tenantId, Math.max(1, limit));
    }

    @Override
    public boolean hasActiveApplyReplay(String tenantId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM amis_replay_job WHERE tenant_id=? AND mode='APPLY' "
                        + "AND status IN ('PENDING','RUNNING')",
                Long.class, tenantId);
        return count != null && count > 0;
    }

    private OutboxRecord mapOutbox(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new OutboxRecord(
                rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), OutboxStatus.valueOf(rs.getString(8)),
                rs.getString(9), inst(rs.getTimestamp(10)), rs.getInt(11),
                inst(rs.getTimestamp(12)), rs.getString(13), inst(rs.getTimestamp(14)),
                inst(rs.getTimestamp(15)));
    }

    private RawNotification mapNotification(java.sql.ResultSet rs) throws java.sql.SQLException {
        String fmt = rs.getString(15);
        return new RawNotification(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                inst(rs.getTimestamp(5)), rs.getString(6), rs.getInt(7), rs.getString(8),
                RawStoragePolicy.valueOf(rs.getString(9)), rs.getString(10),
                readStringList(rs.getString(11)), rs.getInt(12), rs.getInt(13),
                NotificationStatus.valueOf(rs.getString(14)),
                fmt == null ? null : FormatType.valueOf(fmt), rs.getString(16));
    }

    private String writeJson(Object obj) {
        try {
            return mapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new IllegalStateException("Sérialisation JSON AMIS impossible", ex);
        }
    }

    private <T> T readJson(String json, Class<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (Exception ex) {
            throw new IllegalStateException("Désérialisation JSON AMIS impossible pour " + type.getSimpleName(), ex);
        }
    }

    private List<String> readStringList(String json) {
        try {
            return json == null || json.isBlank() ? List.of() : mapper.readValue(json, STRING_LIST);
        } catch (Exception ex) {
            return List.of();
        }
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant inst(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
