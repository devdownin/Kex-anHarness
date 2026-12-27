// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.AlertEventType;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.AlertTransition;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.ExtractedAlert;
import com.kex.agent.amis.AmisModels.HealthState;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.NotificationStatus;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.ParseStatus;
import com.kex.agent.amis.AmisModels.QuarantineItem;
import com.kex.agent.amis.AmisModels.QuarantineReason;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.RawNotification;
import com.kex.agent.amis.AmisModels.ReconciliationState;
import com.kex.agent.amis.AmisModels.RejectedItem;
import com.kex.agent.amis.AmisModels.SourceHealth;

/**
 * Moteur de traitement, cycle de vie {@link AlertInstance} et quarantaine AMIS (§10 & §13) :
 * <ul>
 *   <li>attribue un {@code instanceSeq} strictement croissant par {@code (tenantId, canonicalKey)}
 *       à l'aide d'un verrouillage à bandes ({@code 256 stripes}) sans contention inter-locataires ;</li>
 *   <li>applique la garde anti-désordre ({@code firing} retardé de {@code startsAt <= lastEndsAt}
 *       ne rouvre jamais une instance {@code RESOLVED}) ;</li>
 *   <li>consomme les alertes {@code Watchdog} pour la santé de source sans émettre d'alerte métier ;</li>
 *   <li>isole en quarantaine les payloads inconnus, ambigus, partiels ou en overflow.</li>
 * </ul>
 */
public final class AlertLifecycleService {

    private static final int LOCK_STRIPES = 256;

    public record ProcessingSummary(
            NotificationStatus status,
            int eventsEmitted,
            int quarantinedCount,
            int lateDuplicatesIgnored,
            boolean watchdogConsumed,
            List<AlertEvent> events) {}

    private final AmisStore store;
    private final ParserRegistry parserRegistry;
    private final CanonicalNormalizer normalizer;
    private final SourceRegistryService sourceRegistry;
    private final AmisAuditService audit;
    private final AmisMetrics metrics;
    private final Clock clock;
    private final DeclarativeParserService declarativeParsers;
    private final AmisOutboxService outboxService;
    private final ReentrantLock[] keyLocks = initLocks();

    public AlertLifecycleService(AmisStore store, ParserRegistry parserRegistry,
                                 CanonicalNormalizer normalizer, SourceRegistryService sourceRegistry,
                                 AmisAuditService audit, AmisMetrics metrics, Clock clock) {
        this(store, parserRegistry, normalizer, sourceRegistry, audit, metrics, clock, null, null);
    }

    public AlertLifecycleService(AmisStore store, ParserRegistry parserRegistry,
                                 CanonicalNormalizer normalizer, SourceRegistryService sourceRegistry,
                                 AmisAuditService audit, AmisMetrics metrics, Clock clock,
                                 DeclarativeParserService declarativeParsers, AmisOutboxService outboxService) {
        this.store = store;
        this.parserRegistry = parserRegistry;
        this.normalizer = normalizer;
        this.sourceRegistry = sourceRegistry;
        this.audit = audit;
        this.metrics = metrics;
        this.clock = clock;
        this.declarativeParsers = declarativeParsers;
        this.outboxService = outboxService;
    }

    private static ReentrantLock[] initLocks() {
        ReentrantLock[] locks = new ReentrantLock[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    private ReentrantLock lockFor(String tenantId, String canonicalKey) {
        int idx = Math.floorMod((tenantId + ":" + canonicalKey).hashCode(), LOCK_STRIPES);
        return keyLocks[idx];
    }

    public ProcessingSummary processNotification(MonitoringSource source, RawNotification raw,
                                                 JsonNode parsedJson, EventOrigin origin) {
        Instant started = clock.instant();
        List<AlertPayloadParser> activeDeclarative = declarativeParsers == null
                ? List.of() : declarativeParsers.activeParsersFor(source.tenantId());
        ParserRegistry.Resolution resolution = parserRegistry.resolve(parsedJson, source, activeDeclarative);
        store.saveDetection(source.tenantId(), raw.id(), resolution.detection());

        if (resolution.ambiguous()) {
            if (declarativeParsers != null) {
                declarativeParsers.observeShadowParsers(source, raw.id(), parsedJson, List.of());
            }
            createQuarantine(source, raw, QuarantineReason.AMBIGUOUS_PARSER,
                    resolution.detection().structureHash(), resolution.attemptedParsers(),
                    "Ambiguïté entre parseurs de même priorité : " + resolution.detection().warnings());
            updateNotification(raw, NotificationStatus.QUARANTINED, resolution.detection().format(),
                    resolution.detection().structureHash(), raw.overflowCount());
            return new ProcessingSummary(NotificationStatus.QUARANTINED, 0, 1, 0, false, List.of());
        }

        if (resolution.parser().isEmpty()) {
            if (declarativeParsers != null) {
                declarativeParsers.observeShadowParsers(source, raw.id(), parsedJson, List.of());
            }
            createQuarantine(source, raw, QuarantineReason.UNKNOWN_FORMAT,
                    resolution.detection().structureHash(), resolution.attemptedParsers(),
                    "Format JSON non reconnu (structure_hash=" + resolution.detection().structureHash() + ")");
            updateNotification(raw, NotificationStatus.QUARANTINED, resolution.detection().format(),
                    resolution.detection().structureHash(), raw.overflowCount());
            return new ProcessingSummary(NotificationStatus.QUARANTINED, 0, 1, 0, false, List.of());
        }

        AlertPayloadParser parser = resolution.parser().get();
        ParseResult result = parser.parse(parsedJson,
                new AlertPayloadParser.ParseContext(source, source.maxAlertsPerPayload()));
        Duration elapsed = Duration.between(started, clock.instant());
        metrics.recordParserExecution(parser.parserId(), "active", result.status().name().toLowerCase(), elapsed);

        if (declarativeParsers != null) {
            declarativeParsers.observeShadowParsers(source, raw.id(), parsedJson, result.extracted());
        }

        Map<String, String> linkedExternalLabels = resolveLinkedExternalLabels(source);
        List<AlertEvent> emitted = new ArrayList<>();
        int quarantined = 0;
        int lateDuplicates = 0;
        boolean watchdogSeen = false;

        for (RejectedItem rej : result.rejectedItems()) {
            createQuarantine(source, raw, rej.reason(), resolution.detection().structureHash(),
                    List.of(parser.parserId() + "@" + parser.parserVersion()), rej.message());
            quarantined++;
        }

        for (ExtractedAlert extracted : result.extracted()) {
            if (extracted.watchdog()) {
                sourceRegistry.recordWatchdog(source);
                watchdogSeen = true;
                continue;
            }
            CanonicalNormalizer.NormalizedAlert norm = normalizer.normalize(
                    source, linkedExternalLabels, extracted, raw.receivedAt(), origin);
            Optional<AlertEvent> event = applyTransition(source, raw, norm,
                    parser.parserId(), parser.parserVersion(), origin);
            if (event.isPresent()) {
                emitted.add(event.get());
            } else {
                lateDuplicates++;
            }
        }

        NotificationStatus finalStatus;
        if (result.status() == ParseStatus.FAILED) {
            finalStatus = NotificationStatus.QUARANTINED;
        } else if (result.status() == ParseStatus.PARTIAL || quarantined > 0) {
            finalStatus = NotificationStatus.PARTIAL;
        } else {
            finalStatus = NotificationStatus.PARSED;
        }
        updateNotification(raw, finalStatus, resolution.detection().format(),
                resolution.detection().structureHash(), raw.overflowCount());
        return new ProcessingSummary(finalStatus, emitted.size(), quarantined, lateDuplicates, watchdogSeen,
                List.copyOf(emitted));
    }

    /**
     * Applique la transition d'état sur {@link AlertInstance} avec séquence {@code instanceSeq}
     * monotone et garde anti-désordre (§10), synchronisée finement par
     * {@code (tenantId, canonicalKey)}. Retourne {@link Optional#empty()} si l'événement est un
     * {@code LATE_DUPLICATE} ignoré.
     */
    public Optional<AlertEvent> applyTransition(MonitoringSource source, RawNotification raw,
                                                CanonicalNormalizer.NormalizedAlert norm,
                                                String parserId, String parserVersion,
                                                EventOrigin origin) {
        ReentrantLock lock = lockFor(source.tenantId(), norm.canonicalKey());
        lock.lock();
        try {
            return applyTransitionLocked(source, raw, norm, parserId, parserVersion, origin);
        } finally {
            lock.unlock();
        }
    }

    private Optional<AlertEvent> applyTransitionLocked(MonitoringSource source, RawNotification raw,
                                                       CanonicalNormalizer.NormalizedAlert norm,
                                                       String parserId, String parserVersion,
                                                       EventOrigin origin) {
        Instant now = clock.instant();
        Optional<AlertInstance> existingOpt = store.findAlertInstanceByCanonicalKey(
                source.tenantId(), norm.canonicalKey());

        ReconciliationState reconciliation = origin == EventOrigin.ALERTMANAGER_PUSH
                ? ReconciliationState.PUSH_ONLY
                : (origin == EventOrigin.PROMETHEUS_PULL
                        ? ReconciliationState.PULL_ONLY : ReconciliationState.NOT_APPLICABLE);

        if (existingOpt.isEmpty()) {
            String instanceId = UUID.randomUUID().toString();
            String cycleId = newCycleId(norm.occurredAt());
            long seq = 1L;
            AlertStatus status = norm.status();
            AlertEventType eventType = eventTypeFor(null, status);
            AlertEvent event = normalizer.buildEvent(source, raw, norm, eventType, cycleId, seq,
                    parserId, parserVersion, origin, reconciliation);
            Instant lastEnds = status == AlertStatus.RESOLVED
                    ? (norm.endsAt() != null ? norm.endsAt() : norm.occurredAt()) : null;
            AlertInstance created = new AlertInstance(
                    instanceId, source.tenantId(), norm.canonicalKey(), source.id(), source.sourceKey(),
                    norm.raw().name(), cycleId, seq, status, norm.suppression(), norm.severityNormalized(),
                    norm.severityRaw(), norm.startsAt(), norm.endsAt(), norm.occurredAt(), now, lastEnds,
                    reconciliation, norm.resource(), norm.labels(), norm.annotations());
            store.saveAlertInstance(created);
            store.saveTransition(new AlertTransition(UUID.randomUUID().toString(), instanceId, source.tenantId(),
                    seq, cycleId, null, status, event.eventId(), "initial:" + origin, now));
            store.saveEvent(event);
            if (outboxService != null) {
                outboxService.enqueueAlertEvent(event);
            }
            return Optional.of(event);
        }

        AlertInstance cur = existingOpt.get();
        AlertStatus incoming = norm.status();

        // Garde anti-désordre (§10.2) : un firing retardé ne rouvre pas une alerte résolue plus récemment.
        if (cur.status() == AlertStatus.RESOLVED && incoming == AlertStatus.FIRING) {
            Instant refEnd = cur.lastEndsAt() != null ? cur.lastEndsAt() : cur.lastOccurredAt();
            Instant incStart = norm.startsAt() != null ? norm.startsAt() : norm.occurredAt();
            if (refEnd != null && incStart != null && !incStart.isAfter(refEnd)) {
                return Optional.empty(); // LATE_DUPLICATE ignoré
            }
        }
        // Même garde pour un replay/événement plus ancien sur une alerte déjà résolue.
        if (origin == EventOrigin.REPLAY && cur.lastOccurredAt() != null
                && norm.occurredAt().isBefore(cur.lastOccurredAt())) {
            return Optional.empty();
        }

        boolean newCycle = (cur.status() == AlertStatus.RESOLVED && incoming == AlertStatus.FIRING);
        String cycleId = newCycle ? newCycleId(norm.occurredAt()) : cur.cycleId();
        long nextSeq = cur.instanceSeq() + 1L;
        AlertEventType eventType = eventTypeFor(cur.status(), incoming);

        boolean fresher = cur.lastOccurredAt() == null || !norm.occurredAt().isBefore(cur.lastOccurredAt());
        Map<String, String> labels = (newCycle || fresher) ? norm.labels() : cur.labels();
        Map<String, String> annotations = (newCycle || fresher) ? norm.annotations() : cur.annotations();
        Instant lastOccurred = fresher ? norm.occurredAt() : cur.lastOccurredAt();
        Instant lastEnds = incoming == AlertStatus.RESOLVED
                ? (norm.endsAt() != null ? norm.endsAt() : norm.occurredAt())
                : (newCycle ? null : cur.lastEndsAt());

        ReconciliationState nextReconciliation = reconciliation;
        if (!newCycle && cur.status() == AlertStatus.FIRING && incoming == AlertStatus.FIRING) {
            if ((cur.reconciliation() == ReconciliationState.PULL_ONLY && origin == EventOrigin.ALERTMANAGER_PUSH)
                    || (cur.reconciliation() == ReconciliationState.PUSH_ONLY && origin == EventOrigin.PROMETHEUS_PULL)
                    || cur.reconciliation() == ReconciliationState.CONFIRMED_PUSH_PULL) {
                nextReconciliation = ReconciliationState.CONFIRMED_PUSH_PULL;
            }
        }

        AlertEvent event = normalizer.buildEvent(source, raw, norm, eventType, cycleId, nextSeq,
                parserId, parserVersion, origin, nextReconciliation);

        AlertInstance updated = new AlertInstance(
                cur.id(), cur.tenantId(), cur.canonicalKey(), cur.sourceId(), cur.sourceKey(),
                cur.alertName(), cycleId, nextSeq, incoming, norm.suppression(),
                fresher ? norm.severityNormalized() : cur.severityNormalized(),
                fresher ? norm.severityRaw() : cur.severityRaw(),
                newCycle ? norm.startsAt() : (cur.startsAt() != null ? cur.startsAt() : norm.startsAt()),
                incoming == AlertStatus.RESOLVED ? lastEnds : (newCycle ? null : cur.endsAt()),
                lastOccurred, now, lastEnds, nextReconciliation,
                fresher ? norm.resource() : cur.resource(),
                labels, annotations);

        store.saveAlertInstance(updated);
        store.saveTransition(new AlertTransition(UUID.randomUUID().toString(), cur.id(), cur.tenantId(),
                nextSeq, cycleId, cur.status(), incoming, event.eventId(),
                newCycle ? "new_cycle" : "update:" + origin, now));
        store.saveEvent(event);
        if (outboxService != null) {
            outboxService.enqueueAlertEvent(event);
        }
        return Optional.of(event);
    }

    /**
     * Évalue l'expiration ({@code stale_after}) des instances {@code FIRING}/{@code UNKNOWN} d'une
     * source (§5.5 / §10.1) : bascule en {@code STALE} si la source est {@code UP}, ou
     * {@code UNKNOWN} si la source est {@code DOWN} — jamais en {@code RESOLVED}.
     */
    public List<AlertInstance> evaluateStaleInstances(MonitoringSource source) {
        Instant now = clock.instant();
        SourceHealth health = store.findHealth(source.tenantId(), source.id())
                .orElseGet(() -> SourceHealth.initial(source.id(), source.tenantId(), now));
        AlertStatus targetStatus = health.state() == HealthState.DOWN ? AlertStatus.UNKNOWN : AlertStatus.STALE;
        List<AlertInstance> transitioned = new ArrayList<>();
        for (AlertInstance candidate : store.listAlertInstances(
                source.tenantId(), null, null, source.sourceKey(), 10_000)) {
            if (candidate.status() != AlertStatus.FIRING && candidate.status() != AlertStatus.UNKNOWN) continue;
            if (candidate.status() == targetStatus) continue;
            if (Duration.between(candidate.lastObservedAt(), now).compareTo(source.staleAfter()) <= 0) continue;
            ReentrantLock lock = lockFor(candidate.tenantId(), candidate.canonicalKey());
            lock.lock();
            try {
                AlertInstance cur = store.findAlertInstanceById(candidate.tenantId(), candidate.id()).orElse(null);
                if (cur == null) continue;
                if (cur.status() != AlertStatus.FIRING && cur.status() != AlertStatus.UNKNOWN) continue;
                if (cur.status() == targetStatus) continue;
                if (Duration.between(cur.lastObservedAt(), now).compareTo(source.staleAfter()) <= 0) continue;
                long nextSeq = cur.instanceSeq() + 1L;
                AlertInstance next = new AlertInstance(
                        cur.id(), cur.tenantId(), cur.canonicalKey(), cur.sourceId(), cur.sourceKey(),
                        cur.alertName(), cur.cycleId(), nextSeq, targetStatus, cur.suppression(),
                        cur.severityNormalized(), cur.severityRaw(), cur.startsAt(), cur.endsAt(),
                        cur.lastOccurredAt(), now, cur.lastEndsAt(), cur.reconciliation(),
                        cur.resource(), cur.labels(), cur.annotations());
                store.saveAlertInstance(next);
                store.saveTransition(new AlertTransition(UUID.randomUUID().toString(), cur.id(), cur.tenantId(),
                        nextSeq, cur.cycleId(), cur.status(), targetStatus, null,
                        "stale_after_exceeded:source_" + health.state(), now));
                transitioned.add(next);
            } finally {
                lock.unlock();
            }
        }
        return transitioned;
    }

    public QuarantineItem dismissQuarantine(String tenantId, String actor, String quarantineId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Un motif est obligatoire pour clore un élément de quarantaine");
        }
        QuarantineItem item = store.findQuarantine(tenantId, quarantineId)
                .orElseThrow(() -> new IllegalArgumentException("Élément de quarantaine introuvable : " + quarantineId));
        QuarantineItem updated = new QuarantineItem(
                item.id(), item.tenantId(), item.sourceId(), item.sourceKey(), item.rawNotificationId(),
                item.reason(), QuarantineStatus.DISMISSED, item.structureHash(), item.detectorVersion(),
                item.attemptedParsers(), item.errorMessage(), item.attempts(), item.createdAt(),
                clock.instant(), actor, reason.trim());
        store.saveQuarantine(updated);
        audit.record(tenantId, actor, "QUARANTINE_DISMISSED", "QUARANTINE_ITEM", quarantineId, reason.trim(), null);
        return updated;
    }

    private QuarantineItem createQuarantine(MonitoringSource source, RawNotification raw, QuarantineReason reason,
                                            String structureHash, List<String> attemptedParsers, String errorMessage) {
        Instant now = clock.instant();
        QuarantineItem item = new QuarantineItem(
                UUID.randomUUID().toString(), source.tenantId(), source.id(), source.sourceKey(), raw.id(),
                reason, QuarantineStatus.OPEN, structureHash, ParserRegistry.DETECTOR_VERSION,
                attemptedParsers, errorMessage, 1, now, now, null, null);
        store.saveQuarantine(item);
        metrics.recordQuarantined(source.tenantId(), source.sourceKey(), reason);
        return item;
    }

    private void updateNotification(RawNotification raw, NotificationStatus status, AmisModels.FormatType format,
                                    String structureHash, int overflowCount) {
        store.saveNotification(new RawNotification(
                raw.id(), raw.tenantId(), raw.sourceId(), raw.sourceKey(), raw.receivedAt(),
                raw.contentType(), raw.sizeBytes(), raw.sha256Raw(), raw.storagePolicy(), raw.storedPayload(),
                raw.scrubbedFields(), raw.truncatedBySender(), overflowCount, status, format, structureHash));
    }

    private Map<String, String> resolveLinkedExternalLabels(MonitoringSource source) {
        if (source.linkedPrometheusSourceId() == null || source.linkedPrometheusSourceId().isBlank()) {
            return Map.of();
        }
        return store.findSourceById(source.tenantId(), source.linkedPrometheusSourceId())
                .map(MonitoringSource::externalLabels)
                .orElse(Map.of());
    }

    private static AlertEventType eventTypeFor(AlertStatus prev, AlertStatus next) {
        return switch (next) {
            case FIRING -> prev == AlertStatus.FIRING ? AlertEventType.ALERT_UPDATED : AlertEventType.ALERT_FIRING;
            case RESOLVED -> AlertEventType.ALERT_RESOLVED;
            case STALE -> AlertEventType.ALERT_STALE;
            case UNKNOWN -> AlertEventType.ALERT_UNKNOWN;
        };
    }

    private static String newCycleId(Instant occurredAt) {
        return "cyc-" + occurredAt.toEpochMilli() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
