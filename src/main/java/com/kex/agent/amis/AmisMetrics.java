// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Métriques Micrometer / Prometheus à faible cardinalité d'AMIS (§16.1). Aucun fingerprint,
 * identifiant de notification, alertname ou URL libre n'est jamais utilisé comme label. Le label
 * {@code tenant_id} est borné (bascule sur {@code _other} au-delà de 100 locataires distincts).
 */
public final class AmisMetrics {

    private static final int MAX_TENANT_LABELS = 100;

    private final MeterRegistry registry;
    private final Map<String, Boolean> knownTenants = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> healthStateGauges = new ConcurrentHashMap<>();

    public AmisMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordWebhookRequest(String tenantId, String sourceKey, int httpStatus) {
        if (registry == null) return;
        Counter.builder("argos.amis.webhook.requests")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("source_key", safe(sourceKey))
                .tag("http_status", String.valueOf(httpStatus))
                .register(registry)
                .increment();
    }

    public void recordWebhookRejected(String tenantId, String sourceKey, String reason) {
        if (registry == null) return;
        Counter.builder("argos.amis.webhook.rejected")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("source_key", safe(sourceKey))
                .tag("reason", safe(reason))
                .register(registry)
                .increment();
    }

    public void recordTruncatedAlerts(String tenantId, String sourceKey, int count) {
        if (registry == null || count <= 0) return;
        Counter.builder("argos.amis.webhook.truncated.alerts")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("source_key", safe(sourceKey))
                .register(registry)
                .increment(count);
    }

    public void recordOverflowAlerts(String tenantId, String sourceKey, int count) {
        if (registry == null || count <= 0) return;
        Counter.builder("argos.amis.webhook.overflow.alerts")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("source_key", safe(sourceKey))
                .register(registry)
                .increment(count);
    }

    public void recordPersistDuration(String sourceKey, Duration duration) {
        if (registry == null || duration == null) return;
        Timer.builder("argos.amis.payload.persist.duration")
                .tag("source_key", safe(sourceKey))
                .register(registry)
                .record(duration);
    }

    public void recordQuarantined(String tenantId, String sourceKey, AmisModels.QuarantineReason reason) {
        if (registry == null) return;
        Counter.builder("argos.amis.payloads.quarantined")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("source_key", safe(sourceKey))
                .tag("reason", reason == null ? "unknown" : reason.name().toLowerCase())
                .register(registry)
                .increment();
    }

    public void recordParserExecution(String parserId, String mode, String outcome, Duration duration) {
        if (registry == null) return;
        Counter.builder("argos.amis.parser.executions")
                .tag("parser_id", safe(parserId))
                .tag("mode", safe(mode))
                .tag("outcome", safe(outcome))
                .register(registry)
                .increment();
        if (duration != null) {
            Timer.builder("argos.amis.processing.duration")
                    .tag("parser_id", safe(parserId))
                    .register(registry)
                    .record(duration);
        }
    }

    public void recordPrometheusRequest(String tenantId, String sourceKey, String endpoint,
                                        String outcome, Duration duration) {
        if (registry == null) return;
        Counter.builder("argos.amis.prometheus.requests")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("source_key", safe(sourceKey))
                .tag("endpoint", safe(endpoint))
                .tag("outcome", safe(outcome))
                .register(registry)
                .increment();
        if (duration != null) {
            Timer.builder("argos.amis.prometheus.request.duration")
                    .tag("source_key", safe(sourceKey))
                    .tag("endpoint", safe(endpoint))
                    .register(registry)
                    .record(duration);
        }
    }

    public void recordReconciliationMismatch(String tenantId, String sourceKey, String kind) {
        if (registry == null) return;
        Counter.builder("argos.amis.reconciliation.mismatches")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("source_key", safe(sourceKey))
                .tag("kind", safe(kind))
                .register(registry)
                .increment();
    }

    public void recordOutboxDelivery(String tenantId, String topic, String outcome) {
        if (registry == null) return;
        Counter.builder("argos.amis.outbox.deliveries")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("topic", safe(topic))
                .tag("outcome", safe(outcome))
                .register(registry)
                .increment();
    }

    public void recordReplayJob(String tenantId, String mode, String outcome) {
        if (registry == null) return;
        Counter.builder("argos.amis.replay.jobs")
                .tag("tenant_id", boundedTenant(tenantId))
                .tag("mode", safe(mode))
                .tag("outcome", safe(outcome))
                .register(registry)
                .increment();
    }

    /** Jeu d'états {@code argos_amis_source_health{tenant_id,source_key,state}} (1 pour l'état actif, 0 sinon). */
    public void recordSourceHealth(String tenantId, String sourceKey, AmisModels.HealthState activeState) {
        if (registry == null || activeState == null) return;
        String t = boundedTenant(tenantId);
        String s = safe(sourceKey);
        for (AmisModels.HealthState state : AmisModels.HealthState.values()) {
            String key = t + "|" + s + "|" + state.name();
            AtomicInteger value = healthStateGauges.computeIfAbsent(key, ignored -> {
                AtomicInteger ref = new AtomicInteger(0);
                Gauge.builder("argos.amis.source.health", ref, AtomicInteger::get)
                        .tag("tenant_id", t)
                        .tag("source_key", s)
                        .tag("state", state.name().toLowerCase())
                        .register(registry);
                return ref;
            });
            value.set(state == activeState ? 1 : 0);
        }
    }

    private String boundedTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) return "_unknown";
        if (knownTenants.containsKey(tenantId)) return tenantId;
        if (knownTenants.size() < MAX_TENANT_LABELS) {
            knownTenants.putIfAbsent(tenantId, Boolean.TRUE);
            return tenantId;
        }
        return "_other";
    }

    private static String safe(String value) {
        return (value == null || value.isBlank()) ? "unknown" : value;
    }
}
