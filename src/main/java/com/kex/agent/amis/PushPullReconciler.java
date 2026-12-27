// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.AlertEventType;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.AlertTransition;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.ExtractedAlert;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.ReconciliationState;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.amis.AmisModels.SuppressionState;
import com.kex.agent.supervision.CycleLock;

/**
 * Moteur de réconciliation Push/Pull Prometheus + Alertmanager v2 (§5.5) :
 * <ul>
 *   <li>protégé par {@link CycleLock} afin d'éviter les scrapes concurrents en multi-instance ;</li>
 *   <li>ignore toujours les alertes {@code pending} (jamais promues en {@code FIRING}) ;</li>
 *   <li>si Prometheus est injoignable, met à jour la santé de source sans jamais résoudre une
 *       alerte active ;</li>
 *   <li>qualifie {@link SuppressionState} via {@link AlertmanagerApiClient} (repli sûr vers
 *       {@code UNKNOWN} si l'API Alertmanager v2 n'est pas joignable) ;</li>
 *   <li>applique la fenêtre de grâce avant de basculer une alerte Push {@code FIRING} absente en
 *       Pull vers {@code UNKNOWN} ({@code MISMATCH}), jamais {@code RESOLVED} ;</li>
 *   <li>détecte les divergences de clé canonique ({@code key_divergence}) et les conflits
 *       {@code RESOLVED} Push vs {@code firing} Pull.</li>
 * </ul>
 */
public final class PushPullReconciler {

    public static final Duration DEFAULT_GRACE_WINDOW = Duration.ofMinutes(3);
    private static final String PULL_PARSER_ID = "prometheus-api-alerts";
    private static final String PULL_PARSER_VERSION = "3.0.0";

    public record ReconciliationSummary(
            String sourceKey,
            boolean skippedDueToLock,
            boolean sourceAvailable,
            int pullFiringObserved,
            int pullPendingIgnored,
            int confirmedPushPull,
            int pullOnlyCreated,
            int newCyclesOpened,
            int mismatchesDetected,
            int keyDivergencesDetected,
            int staleTransitioned,
            int watchdogEventsEmitted,
            String errorCategory) {

        static ReconciliationSummary skippedLock(String sourceKey) {
            return new ReconciliationSummary(sourceKey, true, true, 0, 0, 0, 0, 0, 0, 0, 0, 0, "LOCK_BUSY");
        }

        static ReconciliationSummary unavailable(String sourceKey, String errorCategory) {
            return new ReconciliationSummary(sourceKey, false, false, 0, 0, 0, 0, 0, 0, 0, 0, 0, errorCategory);
        }
    }

    private final AmisStore store;
    private final AmisPrometheusClient prometheusClient;
    private final AlertmanagerApiClient alertmanagerApiClient;
    private final CanonicalNormalizer normalizer;
    private final AlertLifecycleService lifecycle;
    private final SourceRegistryService sourceRegistry;
    private final AmisMetrics metrics;
    private final CycleLock cycleLock;
    private final Clock clock;
    private final Duration graceWindow;

    public PushPullReconciler(AmisStore store, AmisPrometheusClient prometheusClient,
                              AlertmanagerApiClient alertmanagerApiClient, CanonicalNormalizer normalizer,
                              AlertLifecycleService lifecycle, SourceRegistryService sourceRegistry,
                              AmisMetrics metrics, CycleLock cycleLock, Clock clock, Duration graceWindow) {
        this.store = store;
        this.prometheusClient = prometheusClient;
        this.alertmanagerApiClient = alertmanagerApiClient;
        this.normalizer = normalizer;
        this.lifecycle = lifecycle;
        this.sourceRegistry = sourceRegistry;
        this.metrics = metrics;
        this.cycleLock = cycleLock;
        this.clock = clock;
        this.graceWindow = graceWindow == null || graceWindow.isNegative() ? DEFAULT_GRACE_WINDOW : graceWindow;
    }

    public ReconciliationSummary reconcile(MonitoringSource promSource) {
        if (promSource == null || promSource.type() != SourceType.PROMETHEUS) {
            throw new IllegalArgumentException("La réconciliation requiert une source de type PROMETHEUS");
        }
        MonitoringSource current = store.findSourceById(promSource.tenantId(), promSource.id()).orElse(promSource);
        if (!cycleLock.acquire()) {
            return ReconciliationSummary.skippedLock(current.sourceKey());
        }
        try {
            return doReconcile(current);
        } finally {
            cycleLock.release();
        }
    }

    private ReconciliationSummary doReconcile(MonitoringSource promSource) {
        Instant started = clock.instant();
        AmisPrometheusClient.PullAlertsResult pullResult;
        try {
            pullResult = prometheusClient.fetchAlerts(promSource);
        } catch (AmisPrometheusClient.UnavailableException ex) {
            long latency = Math.max(0L, Duration.between(started, clock.instant()).toMillis());
            sourceRegistry.recordPullFailure(promSource, ex.errorCategory(), latency);
            return ReconciliationSummary.unavailable(promSource.sourceKey(), ex.errorCategory());
        } catch (AmisEndpointValidator.SecurityException ex) {
            long latency = Math.max(0L, Duration.between(started, clock.instant()).toMillis());
            sourceRegistry.recordPullFailure(promSource, "SSRF", latency);
            return ReconciliationSummary.unavailable(promSource.sourceKey(), "SSRF");
        }

        Instant now = clock.instant();
        long latency = Math.max(0L, Duration.between(started, now).toMillis());
        sourceRegistry.recordPullSuccess(promSource, latency);

        List<MonitoringSource> linkedAms = findLinkedAlertmanagers(promSource);
        Map<String, SuppressionState> amSuppressionByKey = loadAlertmanagerSuppressions(promSource, linkedAms);
        Set<String> watchdogNames = collectWatchdogNames(promSource, linkedAms);

        Set<String> pullFiringKeys = new LinkedHashSet<>();
        Set<String> pullFiringNames = new LinkedHashSet<>();

        int pullFiringObserved = 0;
        int pullPendingIgnored = 0;
        int confirmedPushPull = 0;
        int pullOnlyCreated = 0;
        int newCyclesOpened = 0;
        int mismatchesDetected = 0;

        for (AmisPrometheusClient.PullAlert alert : pullResult.alerts()) {
            if (alert.isPending()) {
                pullPendingIgnored++;
                continue;
            }
            if (!alert.isFiring()) {
                continue;
            }
            String alertName = alert.labels().get("alertname");
            if (alertName == null || alertName.isBlank()) {
                continue;
            }
            if (watchdogNames.contains(alertName)) {
                continue;
            }
            pullFiringObserved++;

            String canonicalKey = CanonicalNormalizer.computeCanonicalKey(
                    promSource.tenantId(), promSource.dedupScope(), alertName,
                    alert.labels(), promSource.ignoredLabels(), promSource.externalLabels(),
                    EventOrigin.PROMETHEUS_PULL);
            pullFiringKeys.add(canonicalKey);
            pullFiringNames.add(alertName);

            SuppressionState amSuppression = amSuppressionByKey.getOrDefault(canonicalKey, SuppressionState.UNKNOWN);
            Optional<AlertInstance> existingOpt = store.findAlertInstanceByCanonicalKey(
                    promSource.tenantId(), canonicalKey);

            if (existingOpt.isEmpty()) {
                CanonicalNormalizer.NormalizedAlert norm = normalizePullAlert(promSource, alert, alertName, now, amSuppression);
                lifecycle.applyTransition(promSource, null, norm, PULL_PARSER_ID, PULL_PARSER_VERSION,
                        EventOrigin.PROMETHEUS_PULL);
                pullOnlyCreated++;
                continue;
            }

            AlertInstance cur = existingOpt.get();
            if (cur.status() == AlertStatus.FIRING) {
                ReconciliationState nextRec = cur.reconciliation() == ReconciliationState.PULL_ONLY
                        ? ReconciliationState.PULL_ONLY
                        : ReconciliationState.CONFIRMED_PUSH_PULL;
                SuppressionState nextSupp = amSuppression != SuppressionState.UNKNOWN
                        ? amSuppression : cur.suppression();
                AlertInstance refreshed = new AlertInstance(
                        cur.id(), cur.tenantId(), cur.canonicalKey(), cur.sourceId(), cur.sourceKey(),
                        cur.alertName(), cur.cycleId(), cur.instanceSeq(), AlertStatus.FIRING, nextSupp,
                        cur.severityNormalized(), cur.severityRaw(), cur.startsAt(), cur.endsAt(),
                        cur.lastOccurredAt(), now, cur.lastEndsAt(), nextRec,
                        cur.resource(), cur.labels(), cur.annotations());
                store.saveAlertInstance(refreshed);
                if (nextRec == ReconciliationState.CONFIRMED_PUSH_PULL) {
                    confirmedPushPull++;
                }
            } else if (cur.status() == AlertStatus.RESOLVED) {
                Instant refEnd = cur.lastEndsAt() != null ? cur.lastEndsAt() : cur.lastOccurredAt();
                if (alert.activeAt() != null && refEnd != null && alert.activeAt().isAfter(refEnd)) {
                    CanonicalNormalizer.NormalizedAlert norm = normalizePullAlert(
                            promSource, alert, alertName, now, amSuppression);
                    lifecycle.applyTransition(promSource, null, norm, PULL_PARSER_ID, PULL_PARSER_VERSION,
                            EventOrigin.PROMETHEUS_PULL);
                    newCyclesOpened++;
                } else {
                    transitionToUnknownMismatch(promSource, cur, now, amSuppression,
                            "reconcile:resolved_but_pull_firing", "resolved_but_pull_firing");
                    mismatchesDetected++;
                }
            } else {
                // Instance STALE ou UNKNOWN toujours active côté Prometheus Pull -> retour en FIRING.
                CanonicalNormalizer.NormalizedAlert norm = normalizePullAlert(promSource, alert, alertName, now, amSuppression);
                lifecycle.applyTransition(promSource, null, norm, PULL_PARSER_ID, PULL_PARSER_VERSION,
                        EventOrigin.PROMETHEUS_PULL);
                confirmedPushPull++;
            }
        }

        // Vérifie les instances FIRING en base absentes du Pull alors que Prometheus est UP (§5.5).
        int keyDivergences = 0;
        Set<String> scopedSourceKeys = new LinkedHashSet<>();
        scopedSourceKeys.add(promSource.sourceKey());
        for (MonitoringSource am : linkedAms) {
            scopedSourceKeys.add(am.sourceKey());
        }
        for (String srcKey : scopedSourceKeys) {
            List<AlertInstance> active = store.listAlertInstances(
                    promSource.tenantId(), AlertStatus.FIRING, null, srcKey, 10_000);
            for (AlertInstance inst : active) {
                if (pullFiringKeys.contains(inst.canonicalKey())) {
                    continue;
                }
                if (pullFiringNames.contains(inst.alertName())) {
                    metrics.recordReconciliationMismatch(promSource.tenantId(), promSource.sourceKey(), "key_divergence");
                    keyDivergences++;
                }
                Duration absence = Duration.between(inst.lastObservedAt(), now);
                if (absence.compareTo(graceWindow) > 0) {
                    transitionToUnknownMismatch(promSource, inst, now, inst.suppression(),
                            "reconcile:push_firing_pull_absent_after_grace", "push_firing_pull_absent");
                    mismatchesDetected++;
                }
            }
        }

        // Watchdog + expiration stale_after des sources liées.
        int watchdogEvents = 0;
        int staleTransitioned = lifecycle.evaluateStaleInstances(promSource).size();
        for (MonitoringSource am : linkedAms) {
            if (sourceRegistry.evaluateWatchdog(am).isPresent()) {
                watchdogEvents++;
            }
            staleTransitioned += lifecycle.evaluateStaleInstances(am).size();
        }

        return new ReconciliationSummary(
                promSource.sourceKey(), false, true,
                pullFiringObserved, pullPendingIgnored, confirmedPushPull, pullOnlyCreated,
                newCyclesOpened, mismatchesDetected, keyDivergences, staleTransitioned, watchdogEvents, null);
    }

    private void transitionToUnknownMismatch(MonitoringSource promSource, AlertInstance cur, Instant now,
                                             SuppressionState suppression, String reason, String metricKind) {
        long nextSeq = cur.instanceSeq() + 1L;
        AlertInstance updated = new AlertInstance(
                cur.id(), cur.tenantId(), cur.canonicalKey(), cur.sourceId(), cur.sourceKey(),
                cur.alertName(), cur.cycleId(), nextSeq, AlertStatus.UNKNOWN, suppression,
                cur.severityNormalized(), cur.severityRaw(), cur.startsAt(), cur.endsAt(),
                cur.lastOccurredAt(), now, cur.lastEndsAt(), ReconciliationState.MISMATCH,
                cur.resource(), cur.labels(), cur.annotations());
        store.saveAlertInstance(updated);

        ExtractedAlert synthetic = new ExtractedAlert(
                cur.alertName(), "unknown", cur.severityRaw(), null, null, null, null, null,
                cur.startsAt() == null ? null : cur.startsAt().toString(),
                cur.endsAt() == null ? null : cur.endsAt().toString(),
                reason, null, cur.labels(), cur.annotations(), Map.of(), false);
        CanonicalNormalizer.NormalizedAlert norm = normalizer.normalize(
                promSource, Map.of(), synthetic, now, EventOrigin.PROMETHEUS_PULL);
        CanonicalNormalizer.NormalizedAlert withSupp = new CanonicalNormalizer.NormalizedAlert(
                cur.canonicalKey(), AlertStatus.UNKNOWN, suppression, cur.severityNormalized(), cur.severityRaw(),
                cur.startsAt(), cur.endsAt(), now, cur.resource(), norm.description(), cur.labels(), cur.annotations(),
                null, null, norm.scrubbedFields(), List.of("RECONCILIATION_MISMATCH:" + metricKind), synthetic);

        AlertEvent event = normalizer.buildEvent(promSource, null, withSupp, AlertEventType.ALERT_UNKNOWN,
                cur.cycleId(), nextSeq, PULL_PARSER_ID, PULL_PARSER_VERSION,
                EventOrigin.PROMETHEUS_PULL, ReconciliationState.MISMATCH);
        store.saveTransition(new AlertTransition(UUID.randomUUID().toString(), cur.id(), cur.tenantId(),
                nextSeq, cur.cycleId(), cur.status(), AlertStatus.UNKNOWN, event.eventId(), reason, now));
        store.saveEvent(event);
        metrics.recordReconciliationMismatch(promSource.tenantId(), promSource.sourceKey(), metricKind);
    }

    private CanonicalNormalizer.NormalizedAlert normalizePullAlert(MonitoringSource promSource,
                                                                   AmisPrometheusClient.PullAlert alert,
                                                                   String alertName, Instant now,
                                                                   SuppressionState suppression) {
        ExtractedAlert extracted = new ExtractedAlert(
                alertName,
                "firing",
                alert.labels().get("severity"),
                null,
                null,
                null,
                promSource.baseUrl(),
                null,
                alert.activeAt() == null ? null : alert.activeAt().toString(),
                null,
                alert.annotations().get("summary"),
                alert.annotations().get("description"),
                alert.labels(),
                alert.annotations(),
                alert.value() == null ? Map.of() : Map.of("prometheusValue", alert.value()),
                false);
        CanonicalNormalizer.NormalizedAlert norm = normalizer.normalize(
                promSource, Map.of(), extracted, now, EventOrigin.PROMETHEUS_PULL);
        return new CanonicalNormalizer.NormalizedAlert(
                norm.canonicalKey(), norm.status(), suppression, norm.severityNormalized(), norm.severityRaw(),
                norm.startsAt(), norm.endsAt(), norm.occurredAt(), norm.resource(), norm.description(),
                norm.labels(), norm.annotations(), norm.generatorUrl(), norm.externalUrl(),
                norm.scrubbedFields(), norm.warnings(), norm.raw());
    }

    private List<MonitoringSource> findLinkedAlertmanagers(MonitoringSource promSource) {
        List<MonitoringSource> out = new ArrayList<>();
        for (MonitoringSource s : store.listSources(promSource.tenantId())) {
            if (s.type() == SourceType.ALERTMANAGER
                    && promSource.id().equals(s.linkedPrometheusSourceId())) {
                out.add(s);
            }
        }
        return out;
    }

    private Map<String, SuppressionState> loadAlertmanagerSuppressions(MonitoringSource promSource,
                                                                       List<MonitoringSource> linkedAms) {
        Map<String, SuppressionState> result = new LinkedHashMap<>();
        for (MonitoringSource am : linkedAms) {
            Optional<List<AlertmanagerApiClient.ObservedAmAlert>> fetched = alertmanagerApiClient.fetchAlerts(am);
            if (fetched.isEmpty()) continue;
            Map<String, String> combinedExt = new LinkedHashMap<>(promSource.externalLabels());
            combinedExt.putAll(am.externalLabels());
            for (AlertmanagerApiClient.ObservedAmAlert item : fetched.get()) {
                String name = item.labels().get("alertname");
                if (name == null || name.isBlank()) continue;
                String key = CanonicalNormalizer.computeCanonicalKey(
                        am.tenantId(), am.dedupScope(), name, item.labels(),
                        am.ignoredLabels(), combinedExt, EventOrigin.ALERTMANAGER_PUSH);
                result.put(key, item.suppression());
            }
        }
        return result;
    }

    private static Set<String> collectWatchdogNames(MonitoringSource promSource, List<MonitoringSource> linkedAms) {
        Set<String> names = new LinkedHashSet<>();
        if (promSource.watchdogAlertName() != null && !promSource.watchdogAlertName().isBlank()) {
            names.add(promSource.watchdogAlertName().trim());
        }
        for (MonitoringSource am : linkedAms) {
            if (am.watchdogAlertName() != null && !am.watchdogAlertName().isBlank()) {
                names.add(am.watchdogAlertName().trim());
            }
        }
        return names;
    }
}
