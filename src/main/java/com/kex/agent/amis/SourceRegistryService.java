// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.kex.agent.amis.AmisModels.HealthState;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.RawStoragePolicy;
import com.kex.agent.amis.AmisModels.SourceHealth;
import com.kex.agent.amis.AmisModels.SourceHealthEvent;
import com.kex.agent.amis.AmisModels.SourceType;

/**
 * Registre multi-tenant des sources de supervision AMIS (§4) : CRUD validé anti-SSRF, génération
 * d'{@code endpointId} opaque (>= 128 bits), rotation de secrets sans coupure (double clé),
 * partage automatique de {@code dedup_scope} pour les sources liées et suivi de santé / Watchdog.
 */
public final class SourceRegistryService {

    public record CreateSourceCommand(
            String sourceKey,
            String name,
            SourceType type,
            String baseUrl,
            String linkedPrometheusSourceId,
            String environment,
            String site,
            Boolean enabled,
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
            Integer maxPayloadBytes,
            Integer maxAlertsPerPayload,
            Duration pullInterval,
            Duration discoveryInterval,
            List<String> enforcedLabelMatchers,
            String initialWebhookSecret) {}

    public record CreatedSource(MonitoringSource source, String issuedWebhookSecret) {}

    private final AmisStore store;
    private final AmisEndpointValidator endpointValidator;
    private final AmisSecretStore secretStore;
    private final AmisAuditService audit;
    private final AmisMetrics metrics;
    private final AmisProperties properties;
    private final Clock clock;

    public SourceRegistryService(AmisStore store, AmisEndpointValidator endpointValidator,
                                 AmisSecretStore secretStore, AmisAuditService audit,
                                 AmisMetrics metrics, AmisProperties properties, Clock clock) {
        this.store = store;
        this.endpointValidator = endpointValidator;
        this.secretStore = secretStore;
        this.audit = audit;
        this.metrics = metrics;
        this.properties = properties;
        this.clock = clock;
    }

    public CreatedSource create(String tenantId, String actor, CreateSourceCommand cmd) {
        if (cmd.baseUrl() != null && !cmd.baseUrl().isBlank()) {
            endpointValidator.validate(cmd.baseUrl());
        }
        RawStoragePolicy policy = cmd.rawStoragePolicy() == null
                ? RawStoragePolicy.SCRUBBED_BEFORE_STORE : cmd.rawStoragePolicy();
        if (policy == RawStoragePolicy.ENCRYPTED_RAW && !secretStore.encryptionAvailable()) {
            throw new IllegalArgumentException(
                    "Politique ENCRYPTED_RAW refusée : kex.agent.amis.encryption-key n'est pas configurée");
        }
        String linkedId = cmd.linkedPrometheusSourceId();
        if (linkedId != null && !linkedId.isBlank()) {
            MonitoringSource linked = store.findSourceById(tenantId, linkedId)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Source Prometheus liée introuvable pour ce locataire : " + linkedId));
            if (linked.type() != SourceType.PROMETHEUS) {
                throw new IllegalArgumentException("La source liée doit être de type PROMETHEUS");
            }
        }

        boolean push = cmd.type() == SourceType.ALERTMANAGER || cmd.type() == SourceType.WEBHOOK_GENERIC;
        String endpointId = push ? secretStore.generateOpaqueEndpointId() : null;
        Instant now = clock.instant();
        MonitoringSource source = new MonitoringSource(
                UUID.randomUUID().toString(),
                tenantId,
                cmd.sourceKey(),
                cmd.name(),
                cmd.type(),
                cmd.baseUrl(),
                endpointId,
                linkedId,
                cmd.environment(),
                cmd.site(),
                cmd.enabled() == null || cmd.enabled(),
                policy,
                cmd.authProfileRef(),
                cmd.outboundAuthProfileRef(),
                cmd.tlsProfileRef(),
                cmd.dedupScope(),
                cmd.externalLabels(),
                cmd.ignoredLabels(),
                cmd.labelsMapping(),
                cmd.severityMappingId(),
                cmd.pinnedParserId(),
                cmd.pinnedParserVersion(),
                cmd.expectedRepeatInterval(),
                cmd.staleAfter(),
                cmd.watchdogAlertName(),
                cmd.watchdogRepeatInterval(),
                cmd.maxPayloadBytes() == null ? properties.maxPayloadBytes() : cmd.maxPayloadBytes(),
                cmd.maxAlertsPerPayload() == null ? properties.maxAlertsPerPayload() : cmd.maxAlertsPerPayload(),
                cmd.pullInterval(),
                cmd.discoveryInterval(),
                cmd.enforcedLabelMatchers(),
                now,
                now);
        store.saveSource(source);

        // Si liée à un Prometheus du même locataire, aligne le dedup_scope (§4.1).
        if (linkedId != null && !linkedId.isBlank()) {
            store.findSourceById(tenantId, linkedId).ifPresent(prom -> {
                if (!source.dedupScope().equals(prom.dedupScope())) {
                    store.saveSource(withDedupScope(prom, source.dedupScope(), now));
                }
            });
        }

        SourceHealth health = SourceHealth.initial(source.id(), tenantId, now);
        store.saveHealth(health);
        metrics.recordSourceHealth(tenantId, source.sourceKey(), health.state());

        String issuedSecret = null;
        if (push) {
            issuedSecret = secretStore.registerSecret(endpointId, cmd.initialWebhookSecret()).issuedSecret();
        }
        audit.record(tenantId, actor, "SOURCE_CREATED", "MONITORING_SOURCE", source.id(),
                null, "sourceKey=" + source.sourceKey() + ",type=" + source.type());
        return new CreatedSource(source, issuedSecret);
    }

    public MonitoringSource update(String tenantId, String actor, String id, CreateSourceCommand cmd) {
        MonitoringSource existing = store.findSourceById(tenantId, id)
                .orElseThrow(() -> new IllegalArgumentException("Source introuvable : " + id));
        if (cmd.baseUrl() != null && !cmd.baseUrl().isBlank()) {
            endpointValidator.validate(cmd.baseUrl());
        }
        RawStoragePolicy policy = cmd.rawStoragePolicy() == null
                ? existing.rawStoragePolicy() : cmd.rawStoragePolicy();
        if (policy == RawStoragePolicy.ENCRYPTED_RAW && !secretStore.encryptionAvailable()) {
            throw new IllegalArgumentException(
                    "Politique ENCRYPTED_RAW refusée : kex.agent.amis.encryption-key n'est pas configurée");
        }
        Instant now = clock.instant();
        MonitoringSource updated = new MonitoringSource(
                existing.id(),
                tenantId,
                cmd.sourceKey() == null ? existing.sourceKey() : cmd.sourceKey(),
                cmd.name() == null ? existing.name() : cmd.name(),
                existing.type(),
                cmd.baseUrl() == null ? existing.baseUrl() : cmd.baseUrl(),
                existing.webhookEndpointId(),
                cmd.linkedPrometheusSourceId() == null
                        ? existing.linkedPrometheusSourceId() : cmd.linkedPrometheusSourceId(),
                cmd.environment() == null ? existing.environment() : cmd.environment(),
                cmd.site() == null ? existing.site() : cmd.site(),
                cmd.enabled() == null ? existing.enabled() : cmd.enabled(),
                policy,
                cmd.authProfileRef() == null ? existing.authProfileRef() : cmd.authProfileRef(),
                cmd.outboundAuthProfileRef() == null
                        ? existing.outboundAuthProfileRef() : cmd.outboundAuthProfileRef(),
                cmd.tlsProfileRef() == null ? existing.tlsProfileRef() : cmd.tlsProfileRef(),
                cmd.dedupScope() == null ? existing.dedupScope() : cmd.dedupScope(),
                cmd.externalLabels() == null ? existing.externalLabels() : cmd.externalLabels(),
                cmd.ignoredLabels() == null ? existing.ignoredLabels() : cmd.ignoredLabels(),
                cmd.labelsMapping() == null ? existing.labelsMapping() : cmd.labelsMapping(),
                cmd.severityMappingId() == null ? existing.severityMappingId() : cmd.severityMappingId(),
                cmd.pinnedParserId() == null ? existing.pinnedParserId() : cmd.pinnedParserId(),
                cmd.pinnedParserVersion() == null ? existing.pinnedParserVersion() : cmd.pinnedParserVersion(),
                cmd.expectedRepeatInterval() == null
                        ? existing.expectedRepeatInterval() : cmd.expectedRepeatInterval(),
                cmd.staleAfter() == null ? existing.staleAfter() : cmd.staleAfter(),
                cmd.watchdogAlertName() == null ? existing.watchdogAlertName() : cmd.watchdogAlertName(),
                cmd.watchdogRepeatInterval() == null
                        ? existing.watchdogRepeatInterval() : cmd.watchdogRepeatInterval(),
                cmd.maxPayloadBytes() == null ? existing.maxPayloadBytes() : cmd.maxPayloadBytes(),
                cmd.maxAlertsPerPayload() == null ? existing.maxAlertsPerPayload() : cmd.maxAlertsPerPayload(),
                cmd.pullInterval() == null ? existing.pullInterval() : cmd.pullInterval(),
                cmd.discoveryInterval() == null ? existing.discoveryInterval() : cmd.discoveryInterval(),
                cmd.enforcedLabelMatchers() == null
                        ? existing.enforcedLabelMatchers() : cmd.enforcedLabelMatchers(),
                existing.createdAt(),
                now);
        store.saveSource(updated);
        audit.record(tenantId, actor, "SOURCE_UPDATED", "MONITORING_SOURCE", id,
                null, "sourceKey=" + updated.sourceKey() + ",enabled=" + updated.enabled());
        return updated;
    }

    public boolean disableOrDelete(String tenantId, String actor, String id, boolean hardDelete, String reason) {
        Optional<MonitoringSource> found = store.findSourceById(tenantId, id);
        if (found.isEmpty()) return false;
        MonitoringSource s = found.get();
        if (hardDelete) {
            secretStore.removeEndpoint(s.webhookEndpointId());
            store.deleteSource(tenantId, id);
            audit.record(tenantId, actor, "SOURCE_DELETED", "MONITORING_SOURCE", id, reason, s.sourceKey());
            return true;
        }
        MonitoringSource disabled = new MonitoringSource(
                s.id(), s.tenantId(), s.sourceKey(), s.name(), s.type(), s.baseUrl(),
                s.webhookEndpointId(), s.linkedPrometheusSourceId(), s.environment(), s.site(),
                false, s.rawStoragePolicy(), s.authProfileRef(), s.outboundAuthProfileRef(),
                s.tlsProfileRef(), s.dedupScope(), s.externalLabels(), s.ignoredLabels(),
                s.labelsMapping(), s.severityMappingId(), s.pinnedParserId(), s.pinnedParserVersion(),
                s.expectedRepeatInterval(), s.staleAfter(), s.watchdogAlertName(),
                s.watchdogRepeatInterval(), s.maxPayloadBytes(), s.maxAlertsPerPayload(),
                s.pullInterval(), s.discoveryInterval(), s.enforcedLabelMatchers(),
                s.createdAt(), clock.instant());
        store.saveSource(disabled);
        audit.record(tenantId, actor, "SOURCE_DISABLED", "MONITORING_SOURCE", id, reason, s.sourceKey());
        return true;
    }

    public AmisSecretStore.SecretIssue startSecretRotation(String tenantId, String actor, String sourceId,
                                                           String optionalNewSecret, String reason) {
        MonitoringSource source = store.findSourceById(tenantId, sourceId)
                .orElseThrow(() -> new IllegalArgumentException("Source introuvable : " + sourceId));
        if (source.webhookEndpointId() == null) {
            throw new IllegalArgumentException("Rotation de secret entrant réservée aux sources Push");
        }
        AmisSecretStore.SecretIssue issue = secretStore.startRotation(source.webhookEndpointId(), optionalNewSecret);
        audit.record(tenantId, actor, "SECRET_ROTATION_STARTED", "MONITORING_SOURCE", sourceId,
                reason, "expiresAt=" + issue.status().rotationExpiresAt());
        return issue;
    }

    public AmisSecretStore.RotationStatus completeSecretRotation(String tenantId, String actor, String sourceId,
                                                                 String reason) {
        MonitoringSource source = store.findSourceById(tenantId, sourceId)
                .orElseThrow(() -> new IllegalArgumentException("Source introuvable : " + sourceId));
        if (source.webhookEndpointId() == null) {
            throw new IllegalArgumentException("Rotation de secret entrant réservée aux sources Push");
        }
        AmisSecretStore.RotationStatus status = secretStore.completeRotation(source.webhookEndpointId());
        audit.record(tenantId, actor, "SECRET_ROTATION_COMPLETED", "MONITORING_SOURCE", sourceId,
                reason, "secondaryUsed=" + status.secondaryUsed());
        return status;
    }

    public List<MonitoringSource> list(String tenantId) {
        return store.listSources(tenantId);
    }

    public Optional<MonitoringSource> findById(String tenantId, String id) {
        return store.findSourceById(tenantId, id);
    }

    public Optional<SourceHealth> health(String tenantId, String sourceId) {
        return store.findHealth(tenantId, sourceId);
    }

    public void recordWebhookSuccess(MonitoringSource source, long latencyMs) {
        Instant now = clock.instant();
        SourceHealth prev = store.findHealth(source.tenantId(), source.id())
                .orElseGet(() -> SourceHealth.initial(source.id(), source.tenantId(), now));
        SourceHealth next = new SourceHealth(source.id(), source.tenantId(), HealthState.UP,
                now, prev.lastFailureAt(), latencyMs, 0, null, prev.lastWatchdogAt(), now);
        store.saveHealth(next);
        metrics.recordSourceHealth(source.tenantId(), source.sourceKey(), HealthState.UP);
    }

    public void recordWatchdog(MonitoringSource source) {
        Instant now = clock.instant();
        SourceHealth prev = store.findHealth(source.tenantId(), source.id())
                .orElseGet(() -> SourceHealth.initial(source.id(), source.tenantId(), now));
        SourceHealth next = new SourceHealth(source.id(), source.tenantId(), HealthState.UP,
                now, prev.lastFailureAt(), prev.lastLatencyMs(), 0, null, now, now);
        store.saveHealth(next);
        metrics.recordSourceHealth(source.tenantId(), source.sourceKey(), HealthState.UP);
    }

    public SourceHealth recordPullSuccess(MonitoringSource source, long latencyMs) {
        Instant now = clock.instant();
        SourceHealth prev = store.findHealth(source.tenantId(), source.id())
                .orElseGet(() -> SourceHealth.initial(source.id(), source.tenantId(), now));
        SourceHealth next = new SourceHealth(source.id(), source.tenantId(), HealthState.UP,
                now, prev.lastFailureAt(), latencyMs, 0, null, prev.lastWatchdogAt(), now);
        store.saveHealth(next);
        metrics.recordSourceHealth(source.tenantId(), source.sourceKey(), HealthState.UP);
        return next;
    }

    public Optional<SourceHealthEvent> recordPullFailure(MonitoringSource source, String errorCategory,
                                                         long latencyMs) {
        Instant now = clock.instant();
        SourceHealth prev = store.findHealth(source.tenantId(), source.id())
                .orElseGet(() -> SourceHealth.initial(source.id(), source.tenantId(), now));
        int failures = prev.consecutiveFailures() + 1;
        HealthState target = failures >= 3 ? HealthState.DOWN : HealthState.DEGRADED;
        SourceHealth next = new SourceHealth(source.id(), source.tenantId(), target,
                prev.lastSuccessAt(), now, latencyMs, failures,
                errorCategory == null || errorCategory.isBlank() ? "UNKNOWN" : errorCategory,
                prev.lastWatchdogAt(), now);
        store.saveHealth(next);
        metrics.recordSourceHealth(source.tenantId(), source.sourceKey(), target);
        if (target == prev.state()) {
            return Optional.empty();
        }
        return Optional.of(new SourceHealthEvent(
                UUID.randomUUID().toString(),
                "3.0",
                "SOURCE_HEALTH_CHANGED",
                source.tenantId(),
                now,
                source.id(),
                source.sourceKey(),
                source.type(),
                prev.state(),
                target,
                next.errorCategory(),
                prev.lastSuccessAt() != null ? prev.lastSuccessAt() : source.createdAt()));
    }

    /**
     * Évalue l'expiration du signal {@code Watchdog} (§4.4) : absence au-delà de
     * {@code 2 * watchdogRepeatInterval} -> {@code DEGRADED}, au-delà de
     * {@code 4 * watchdogRepeatInterval} -> {@code DOWN}.
     */
    public Optional<SourceHealthEvent> evaluateWatchdog(MonitoringSource source) {
        if (source.watchdogAlertName() == null || source.watchdogAlertName().isBlank()
                || source.watchdogRepeatInterval() == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        SourceHealth prev = store.findHealth(source.tenantId(), source.id())
                .orElseGet(() -> SourceHealth.initial(source.id(), source.tenantId(), now));
        Instant reference = prev.lastWatchdogAt() != null ? prev.lastWatchdogAt() : source.createdAt();
        Duration elapsed = Duration.between(reference, now);
        Duration degradedThreshold = source.watchdogRepeatInterval().multipliedBy(2);
        Duration downThreshold = source.watchdogRepeatInterval().multipliedBy(4);
        HealthState target = prev.state();
        if (elapsed.compareTo(downThreshold) > 0) {
            target = HealthState.DOWN;
        } else if (elapsed.compareTo(degradedThreshold) > 0) {
            target = HealthState.DEGRADED;
        }
        if (target == prev.state()) {
            return Optional.empty();
        }
        SourceHealth next = new SourceHealth(source.id(), source.tenantId(), target,
                prev.lastSuccessAt(), now, prev.lastLatencyMs(), prev.consecutiveFailures() + 1,
                "WATCHDOG_EXPIRED", prev.lastWatchdogAt(), now);
        store.saveHealth(next);
        metrics.recordSourceHealth(source.tenantId(), source.sourceKey(), target);
        return Optional.of(new SourceHealthEvent(
                UUID.randomUUID().toString(),
                "3.0",
                "SOURCE_HEALTH_CHANGED",
                source.tenantId(),
                now,
                source.id(),
                source.sourceKey(),
                source.type(),
                prev.state(),
                target,
                "WATCHDOG_EXPIRED",
                reference));
    }

    private static MonitoringSource withDedupScope(MonitoringSource s, String dedupScope, Instant now) {
        return new MonitoringSource(
                s.id(), s.tenantId(), s.sourceKey(), s.name(), s.type(), s.baseUrl(),
                s.webhookEndpointId(), s.linkedPrometheusSourceId(), s.environment(), s.site(),
                s.enabled(), s.rawStoragePolicy(), s.authProfileRef(), s.outboundAuthProfileRef(),
                s.tlsProfileRef(), dedupScope, s.externalLabels(), s.ignoredLabels(),
                s.labelsMapping(), s.severityMappingId(), s.pinnedParserId(), s.pinnedParserVersion(),
                s.expectedRepeatInterval(), s.staleAfter(), s.watchdogAlertName(),
                s.watchdogRepeatInterval(), s.maxPayloadBytes(), s.maxAlertsPerPayload(),
                s.pullInterval(), s.discoveryInterval(), s.enforcedLabelMatchers(),
                s.createdAt(), now);
    }
}
