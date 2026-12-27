// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Modèles de domaine immuables du module AMIS v3.0 ({@code docs/ARGOS-SUPERVISION-AMIS.md}) :
 * registre multi-tenant, ingestion brute, registre de rejets, détection/parsing, modèle canonique
 * {@link AlertEvent}, cycle de vie {@link AlertInstance}, quarantaine et audit chaîné.
 */
public final class AmisModels {

    private AmisModels() {}

    public enum SourceType { PROMETHEUS, ALERTMANAGER, WEBHOOK_GENERIC }

    public enum RawStoragePolicy { SCRUBBED_BEFORE_STORE, ENCRYPTED_RAW }

    public enum HealthState { UP, DEGRADED, DOWN, UNKNOWN }

    public enum NotificationStatus { RECEIVED, PARSED, PARTIAL, QUARANTINED, FAILED }

    public enum FormatType {
        PROMETHEUS_ALERTMANAGER_V4,
        PROMETHEUS_ALERTMANAGER_CUSTOM,
        PROMETHEUS_API_ALERTS,
        CUSTOM_DECLARED_FORMAT,
        GENERIC_ALERT_JSON,
        PARTIALLY_RECOGNIZED,
        UNKNOWN_JSON,
        INVALID_JSON
    }

    public enum ParseStatus { SUCCESS, PARTIAL, FAILED }

    public enum AlertStatus { FIRING, RESOLVED, STALE, UNKNOWN }

    public enum SuppressionState { NONE, SILENCED, INHIBITED, UNKNOWN }

    public enum Severity { CRITICAL, HIGH, WARNING, INFO, UNKNOWN }

    public enum MappingConfidence { EXACT, AMBIGUOUS, UNMAPPED }

    public enum EventOrigin { ALERTMANAGER_PUSH, PROMETHEUS_PULL, WEBHOOK_GENERIC, REPLAY }

    public enum ReconciliationState { CONFIRMED_PUSH_PULL, PUSH_ONLY, PULL_ONLY, MISMATCH, NOT_APPLICABLE }

    public enum AlertEventType { ALERT_FIRING, ALERT_UPDATED, ALERT_RESOLVED, ALERT_STALE, ALERT_UNKNOWN }

    public enum QuarantineReason {
        UNKNOWN_FORMAT,
        PARTIAL_EXTRACTION,
        AMBIGUOUS_PARSER,
        SCHEMA_VALIDATION_FAILED,
        NORMALIZATION_ERROR,
        MISSING_REQUIRED_FIELD,
        ALERT_OVERFLOW,
        RETRY_EXHAUSTED
    }

    public enum QuarantineStatus { OPEN, DISMISSED, REPLAYED }

    /**
     * Source de supervision multi-tenant (§4.2). Applique dès la construction les invariants :
     * {@code staleAfter >= 2 * expectedRepeatInterval}, {@code baseUrl} obligatoire si
     * {@code PROMETHEUS}, {@code watchdogRepeatInterval} obligatoire si {@code watchdogAlertName}
     * est défini.
     */
    public record MonitoringSource(
            String id,
            String tenantId,
            String sourceKey,
            String name,
            SourceType type,
            String baseUrl,
            String webhookEndpointId,
            String linkedPrometheusSourceId,
            String environment,
            String site,
            boolean enabled,
            RawStoragePolicy rawStoragePolicy,
            String authProfileRef,
            String outboundAuthProfileRef,
            String tlsProfileRef,
            String dedupScope,
            Map<String, String> externalLabels,
            List<String> ignoredLabels,
            Map<String, List<String>> labelsMapping,
            String severityMappingId,
            String pinnedParserId,
            String pinnedParserVersion,
            Duration expectedRepeatInterval,
            Duration staleAfter,
            String watchdogAlertName,
            Duration watchdogRepeatInterval,
            int maxPayloadBytes,
            int maxAlertsPerPayload,
            Duration pullInterval,
            Duration discoveryInterval,
            List<String> enforcedLabelMatchers,
            Instant createdAt,
            Instant updatedAt) {

        public MonitoringSource {
            id = requireNonBlank(id, "id");
            tenantId = requireNonBlank(tenantId, "tenantId");
            sourceKey = requireNonBlank(sourceKey, "sourceKey");
            name = requireNonBlank(name, "name");
            type = Objects.requireNonNull(type, "type");
            environment = requireNonBlank(environment, "environment");
            rawStoragePolicy = rawStoragePolicy == null ? RawStoragePolicy.SCRUBBED_BEFORE_STORE : rawStoragePolicy;
            dedupScope = (dedupScope == null || dedupScope.isBlank()) ? sourceKey : dedupScope.trim();
            externalLabels = externalLabels == null ? Map.of() : Map.copyOf(externalLabels);
            ignoredLabels = ignoredLabels == null ? List.of() : List.copyOf(ignoredLabels);
            labelsMapping = copyNestedMap(labelsMapping);
            severityMappingId = (severityMappingId == null || severityMappingId.isBlank())
                    ? "default-severity-v1" : severityMappingId.trim();
            expectedRepeatInterval = expectedRepeatInterval == null ? Duration.ofHours(4) : expectedRepeatInterval;
            staleAfter = staleAfter == null ? Duration.ofHours(24) : staleAfter;
            if (expectedRepeatInterval.isNegative() || expectedRepeatInterval.isZero()) {
                throw new IllegalArgumentException("expectedRepeatInterval doit être > 0");
            }
            if (staleAfter.compareTo(expectedRepeatInterval.multipliedBy(2)) < 0) {
                throw new IllegalArgumentException(
                        "staleAfter (" + staleAfter + ") doit être >= 2 * expectedRepeatInterval ("
                                + expectedRepeatInterval.multipliedBy(2) + ")");
            }
            if (type == SourceType.PROMETHEUS && (baseUrl == null || baseUrl.isBlank())) {
                throw new IllegalArgumentException("baseUrl est obligatoire pour une source PROMETHEUS");
            }
            if ((type == SourceType.ALERTMANAGER || type == SourceType.WEBHOOK_GENERIC)
                    && (webhookEndpointId == null || webhookEndpointId.length() < 32)) {
                throw new IllegalArgumentException(
                        "webhookEndpointId opaque (>= 32 caractères / 128 bits) obligatoire pour une source Push");
            }
            if (watchdogAlertName != null && !watchdogAlertName.isBlank()
                    && (watchdogRepeatInterval == null || watchdogRepeatInterval.isNegative()
                            || watchdogRepeatInterval.isZero())) {
                throw new IllegalArgumentException(
                        "watchdogRepeatInterval (> 0) est obligatoire lorsque watchdogAlertName est renseigné");
            }
            maxPayloadBytes = maxPayloadBytes <= 0 ? 1_048_576 : maxPayloadBytes;
            maxAlertsPerPayload = maxAlertsPerPayload <= 0 ? 500 : maxAlertsPerPayload;
            pullInterval = pullInterval == null ? Duration.ofMinutes(1) : pullInterval;
            discoveryInterval = discoveryInterval == null ? Duration.ofMinutes(10) : discoveryInterval;
            enforcedLabelMatchers = enforcedLabelMatchers == null ? List.of() : List.copyOf(enforcedLabelMatchers);
            createdAt = Objects.requireNonNull(createdAt, "createdAt");
            updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        }
    }

    public record SourceHealth(
            String sourceId,
            String tenantId,
            HealthState state,
            Instant lastSuccessAt,
            Instant lastFailureAt,
            Long lastLatencyMs,
            int consecutiveFailures,
            String errorCategory,
            Instant lastWatchdogAt,
            Instant updatedAt) {

        public static SourceHealth initial(String sourceId, String tenantId, Instant now) {
            return new SourceHealth(sourceId, tenantId, HealthState.UNKNOWN, null, null, null, 0, null, null, now);
        }
    }

    public record SourceHealthEvent(
            String eventId,
            String schemaVersion,
            String eventType,
            String tenantId,
            Instant occurredAt,
            String sourceId,
            String sourceKey,
            SourceType sourceType,
            HealthState previousState,
            HealthState currentState,
            String errorCategory,
            Instant since) {}

    public record RawNotification(
            String id,
            String tenantId,
            String sourceId,
            String sourceKey,
            Instant receivedAt,
            String contentType,
            int sizeBytes,
            String sha256Raw,
            RawStoragePolicy storagePolicy,
            String storedPayload,
            List<String> scrubbedFields,
            int truncatedBySender,
            int overflowCount,
            NotificationStatus status,
            FormatType detectedFormat,
            String structureHash) {

        public RawNotification {
            scrubbedFields = scrubbedFields == null ? List.of() : List.copyOf(scrubbedFields);
        }
    }

    /** Entrée du registre de rejets (§6.5) : métadonnées + empreinte, aucun corps conservé. */
    public record IngestionRejection(
            String id,
            String tenantId,
            String sourceId,
            Instant receivedAt,
            String reason,
            int httpStatus,
            int sizeBytes,
            String sha256Raw,
            String remoteAddrHash) {}

    public record DetectionResult(
            FormatType format,
            String schemaVersion,
            double confidence,
            String detectorVersion,
            List<String> matchedRules,
            List<String> warnings,
            String structureHash) {

        public DetectionResult {
            matchedRules = matchedRules == null ? List.of() : List.copyOf(matchedRules);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public record ParserSupportResult(boolean supported, double confidence, List<String> matchedRules) {
        public ParserSupportResult {
            matchedRules = matchedRules == null ? List.of() : List.copyOf(matchedRules);
        }

        public static ParserSupportResult no() {
            return new ParserSupportResult(false, 0.0, List.of());
        }
    }

    public record ExtractedAlert(
            String name,
            String statusRaw,
            String severityRaw,
            String fingerprint,
            String groupKey,
            String receiver,
            String externalUrl,
            String generatorUrl,
            String startsAtRaw,
            String endsAtRaw,
            String summary,
            String details,
            Map<String, String> labels,
            Map<String, String> annotations,
            Map<String, Object> extensions,
            boolean watchdog) {

        public ExtractedAlert {
            labels = labels == null ? Map.of() : Map.copyOf(labels);
            annotations = annotations == null ? Map.of() : Map.copyOf(annotations);
            extensions = extensions == null ? Map.of() : Map.copyOf(extensions);
        }
    }

    public record RejectedItem(int index, QuarantineReason reason, String message, String fingerprint) {}

    public record ParseResult(
            ParseStatus status,
            List<ExtractedAlert> extracted,
            List<RejectedItem> rejectedItems,
            List<String> warnings) {

        public ParseResult {
            extracted = extracted == null ? List.of() : List.copyOf(extracted);
            rejectedItems = rejectedItems == null ? List.of() : List.copyOf(rejectedItems);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public record SourceRef(
            String sourceId,
            String sourceKey,
            SourceType sourceType,
            String environment,
            String site,
            String receiver,
            String externalUrl) {}

    public record AlertPayload(
            String canonicalKey,
            String cycleId,
            String fingerprint,
            String groupKey,
            String name,
            AlertStatus status,
            SuppressionState suppression,
            String severityRaw,
            Severity severityNormalized,
            String severityMappingId,
            Instant startsAt,
            Instant endsAt,
            String generatorUrl) {}

    public record ResourceRef(
            String application,
            String cluster,
            String namespace,
            String instance,
            String topic,
            String consumerGroup,
            MappingConfidence mappingConfidence) {}

    public record AlertDescription(String summary, String details) {}

    public record Provenance(
            String rawNotificationId,
            String rawSha256,
            int truncatedBySender,
            int overflowCount,
            List<String> scrubbedFields,
            String parserId,
            String parserVersion,
            String normalizerVersion,
            EventOrigin origin,
            ReconciliationState reconciliation) {

        public Provenance {
            scrubbedFields = scrubbedFields == null ? List.of() : List.copyOf(scrubbedFields);
        }
    }

    /** Événement canonique ARGOS v3.0 (§9.2). */
    public record AlertEvent(
            String eventId,
            String schemaVersion,
            AlertEventType eventType,
            String tenantId,
            Instant occurredAt,
            Instant receivedAt,
            long instanceSeq,
            SourceRef source,
            AlertPayload alert,
            ResourceRef resource,
            AlertDescription description,
            Map<String, String> labels,
            Map<String, String> annotations,
            Provenance provenance,
            List<String> warnings,
            Map<String, Object> extensions) {

        public AlertEvent {
            labels = labels == null ? Map.of() : Map.copyOf(labels);
            annotations = annotations == null ? Map.of() : Map.copyOf(annotations);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
            extensions = extensions == null ? Map.of() : Map.copyOf(extensions);
        }
    }

    public record AlertInstance(
            String id,
            String tenantId,
            String canonicalKey,
            String sourceId,
            String sourceKey,
            String alertName,
            String cycleId,
            long instanceSeq,
            AlertStatus status,
            SuppressionState suppression,
            Severity severityNormalized,
            String severityRaw,
            Instant startsAt,
            Instant endsAt,
            Instant lastOccurredAt,
            Instant lastObservedAt,
            Instant lastEndsAt,
            ReconciliationState reconciliation,
            ResourceRef resource,
            Map<String, String> labels,
            Map<String, String> annotations) {

        public AlertInstance {
            labels = labels == null ? Map.of() : Map.copyOf(labels);
            annotations = annotations == null ? Map.of() : Map.copyOf(annotations);
        }
    }

    public record AlertTransition(
            String id,
            String alertInstanceId,
            String tenantId,
            long instanceSeq,
            String cycleId,
            AlertStatus previousStatus,
            AlertStatus nextStatus,
            String eventId,
            String reason,
            Instant transitionedAt) {}

    public record QuarantineItem(
            String id,
            String tenantId,
            String sourceId,
            String sourceKey,
            String rawNotificationId,
            QuarantineReason reason,
            QuarantineStatus status,
            String structureHash,
            String detectorVersion,
            List<String> attemptedParsers,
            String errorMessage,
            int attempts,
            Instant createdAt,
            Instant updatedAt,
            String dismissedBy,
            String dismissReason) {

        public QuarantineItem {
            attemptedParsers = attemptedParsers == null ? List.of() : List.copyOf(attemptedParsers);
        }
    }

    public record UnknownFormatGroup(
            String structureHash,
            String tenantId,
            long count,
            Instant firstSeenAt,
            Instant lastSeenAt,
            String sampleNotificationId,
            List<String> sourceKeys) {

        public UnknownFormatGroup {
            sourceKeys = sourceKeys == null ? List.of() : List.copyOf(sourceKeys);
        }
    }

    public record AuditEntry(
            long seq,
            String tenantId,
            String actor,
            String action,
            String targetType,
            String targetId,
            String reason,
            String details,
            Instant occurredAt,
            String previousHash,
            String entryHash) {}

    public record AuditIntegrity(boolean valid, long checked, Long brokenAtSeq, String message) {}

    // ── Lot 4 : DSL déclaratif, Shadow, Outbox shardée & Replay borné ──

    public enum ParserLifecycleState { DRAFT, TESTED, SHADOW, ACTIVE, DEPRECATED, RETIRED }

    public enum OutboxStatus { PENDING, LEASED, PUBLISHED, DEAD_LETTER }

    public enum ReplayMode { DRY_RUN, APPLY }

    public enum ReplayJobStatus { PENDING, RUNNING, COMPLETED, CANCELLED, FAILED }

    public record DslTransformStep(
            String op,
            Map<String, String> lookup,
            String defaultValue,
            String regex,
            Integer groupIndex,
            List<String> fallbackPointers) {

        public DslTransformStep {
            lookup = lookup == null ? Map.of() : Map.copyOf(lookup);
            fallbackPointers = fallbackPointers == null ? List.of() : List.copyOf(fallbackPointers);
        }
    }

    public record FieldMapping(
            String pointer,
            List<DslTransformStep> transforms,
            String literal) {

        public FieldMapping {
            transforms = transforms == null ? List.of() : List.copyOf(transforms);
        }
    }

    public record DeclarativeParserDefinition(
            String id,
            String tenantId,
            String parserId,
            String parserVersion,
            ParserLifecycleState status,
            int priority,
            String sourceIdFilter,
            String structureHashFilter,
            List<String> requiredPointers,
            String itemsPointer,
            FieldMapping nameMapping,
            FieldMapping statusMapping,
            FieldMapping severityMapping,
            FieldMapping startsAtMapping,
            FieldMapping endsAtMapping,
            FieldMapping summaryMapping,
            FieldMapping detailsMapping,
            Map<String, String> labelPointers,
            Map<String, String> annotationPointers,
            String createdBy,
            String promotedBy,
            Instant createdAt,
            Instant updatedAt) {

        public DeclarativeParserDefinition {
            id = requireNonBlank(id, "id");
            tenantId = requireNonBlank(tenantId, "tenantId");
            parserId = requireNonBlank(parserId, "parserId");
            parserVersion = requireNonBlank(parserVersion, "parserVersion");
            status = Objects.requireNonNull(status, "status");
            requiredPointers = requiredPointers == null ? List.of() : List.copyOf(requiredPointers);
            labelPointers = labelPointers == null ? Map.of() : Map.copyOf(labelPointers);
            annotationPointers = annotationPointers == null ? Map.of() : Map.copyOf(annotationPointers);
            createdBy = requireNonBlank(createdBy, "createdBy");
            createdAt = Objects.requireNonNull(createdAt, "createdAt");
            updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        }
    }

    public record ParserShadowResult(
            String id,
            String tenantId,
            String parserId,
            String parserVersion,
            String rawNotificationId,
            boolean matched,
            int activeCount,
            int shadowCount,
            String divergenceSummary,
            Instant observedAt) {}

    public record OutboxRecord(
            String id,
            String tenantId,
            int shard,
            String partitionKey,
            String topic,
            String eventId,
            String payloadJson,
            OutboxStatus status,
            String leasedBy,
            Instant leasedUntil,
            int attempts,
            Instant nextAttemptAt,
            String lastError,
            Instant createdAt,
            Instant publishedAt) {}

    public record ReplayJob(
            String id,
            String tenantId,
            ReplayJobStatus status,
            ReplayMode mode,
            String sourceId,
            String structureHash,
            List<String> quarantineIds,
            Instant fromTime,
            Instant toTime,
            String parserId,
            String parserVersion,
            String reason,
            int maxItems,
            int processed,
            int succeeded,
            int failed,
            int skipped,
            String createdBy,
            Instant createdAt,
            Instant updatedAt,
            Instant finishedAt,
            String lastError) {

        public ReplayJob {
            quarantineIds = quarantineIds == null ? List.of() : List.copyOf(quarantineIds);
        }
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " ne peut pas être vide");
        }
        return value.trim();
    }

    private static Map<String, List<String>> copyNestedMap(Map<String, List<String>> input) {
        if (input == null || input.isEmpty()) return Map.of();
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        input.forEach((k, v) -> out.put(k, v == null ? List.of() : List.copyOf(v)));
        return Map.copyOf(out);
    }
}
