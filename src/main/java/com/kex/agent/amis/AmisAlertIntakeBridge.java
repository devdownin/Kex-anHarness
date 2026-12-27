// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.AlertEventType;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.OutboxRecord;
import com.kex.agent.amis.AmisModels.SuppressionState;
import com.kex.agent.investigation.AlertIntake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Pont AMIS -> Argos Supervisor ({@link AlertIntake}, §12.2 / §13.2 / §18) :
 * <ul>
 *   <li>implémente {@link AlertEventPublisher} pour recevoir les événements normalisés drainés
 *       depuis l'outbox AMIS (et relayer optionnellement vers un éditeur externe tel que Kafka) ;</li>
 *   <li>applique {@link AmisOutboxService.ConsumerSequenceGuard} (idempotence par {@code eventId}
 *       et séquence {@code instanceSeq}, avec resynchronisation autoritative en cas de trou) ;</li>
 *   <li>n'ouvre <strong>jamais</strong> d'investigation pour une alerte {@code SILENCED} ou
 *       {@code INHIBITED} (critère d'acceptation #11) ;</li>
 *   <li>n'ouvre <strong>jamais</strong> d'investigation sur un événement issu d'un {@code REPLAY}
 *       par défaut (§13.2) ;</li>
 *   <li>transmet {@code ALERT_FIRING} à {@link AlertIntake#receive} et {@code ALERT_RESOLVED} à
 *       {@link AlertIntake#resolved}.</li>
 * </ul>
 */
public final class AmisAlertIntakeBridge implements AlertEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(AmisAlertIntakeBridge.class);

    public static final Duration DEFAULT_COOLDOWN = Duration.ofMinutes(15);

    public enum BridgeOutcome {
        FORWARDED_FIRING,
        FORWARDED_RESOLVED,
        IGNORED_DUPLICATE,
        IGNORED_SUPPRESSED,
        IGNORED_REPLAY,
        IGNORED_EVENT_TYPE,
        NO_INTAKE_CONFIGURED
    }

    private final ObjectProvider<AlertIntake> alertIntakeProvider;
    private final AmisStore store;
    private final ObjectMapper objectMapper;
    private final AlertEventPublisher externalDelegate;
    private final AmisOutboxService.ConsumerSequenceGuard sequenceGuard;
    private final boolean autoRun;
    private final Duration cooldown;
    private final boolean openOnReplay;

    public AmisAlertIntakeBridge(ObjectProvider<AlertIntake> alertIntakeProvider,
                                 AmisStore store,
                                 ObjectMapper objectMapper,
                                 AlertEventPublisher externalDelegate,
                                 boolean autoRun,
                                 Duration cooldown,
                                 boolean openOnReplay) {
        this.alertIntakeProvider = alertIntakeProvider;
        this.store = store;
        this.objectMapper = objectMapper;
        this.externalDelegate = externalDelegate;
        this.sequenceGuard = new AmisOutboxService.ConsumerSequenceGuard();
        this.autoRun = autoRun;
        this.cooldown = cooldown == null ? DEFAULT_COOLDOWN : cooldown;
        this.openOnReplay = openOnReplay;
    }

    @Override
    public PublishResult publish(OutboxRecord record) {
        if (record == null) {
            return PublishResult.permanentError("OutboxRecord null");
        }
        if (externalDelegate != null) {
            PublishResult ext = externalDelegate.publish(record);
            if (!ext.delivered()) {
                return ext;
            }
        }
        if (!AmisOutboxService.TOPIC_NORMALIZED.equals(record.topic())) {
            return PublishResult.ok();
        }
        AlertEvent event;
        try {
            event = objectMapper.readValue(record.payloadJson(), AlertEvent.class);
        } catch (Exception ex) {
            return PublishResult.permanentError("Désérialisation AlertEvent impossible : " + ex.getMessage());
        }
        try {
            handleEvent(event);
            return PublishResult.ok();
        } catch (RuntimeException ex) {
            log.warn("Échec du pont AMIS -> AlertIntake pour eventId={} : {}", event.eventId(), ex.getMessage());
            return PublishResult.retryableError("AlertIntake bridge error: " + ex.getMessage());
        }
    }

    /** Traite un {@link AlertEvent} canonique avec toutes les gardes AMIS (§12.2, §13.2, §18). */
    public BridgeOutcome handleEvent(AlertEvent event) {
        if (event == null || event.alert() == null || event.source() == null) {
            return BridgeOutcome.IGNORED_EVENT_TYPE;
        }
        String tenantId = event.tenantId();
        String canonicalKey = event.alert().canonicalKey();

        AmisOutboxService.SequenceDecision seqDecision = sequenceGuard.evaluate(
                tenantId, canonicalKey, event.eventId(), event.instanceSeq());
        if (seqDecision == AmisOutboxService.SequenceDecision.DUPLICATE_IGNORED) {
            return BridgeOutcome.IGNORED_DUPLICATE;
        }
        if (seqDecision == AmisOutboxService.SequenceDecision.GAP_DETECTED) {
            resyncAuthoritative(tenantId, canonicalKey, event.instanceSeq());
        }

        // §13.2 : un événement rejoué n'ouvre pas d'investigation automatiquement par défaut.
        if (!openOnReplay && event.provenance() != null && event.provenance().origin() == EventOrigin.REPLAY) {
            return BridgeOutcome.IGNORED_REPLAY;
        }

        // Critère d'acceptation #11 : une alerte SILENCED ou INHIBITED n'ouvre jamais d'investigation.
        SuppressionState suppression = event.alert().suppression();
        if (suppression == SuppressionState.SILENCED || suppression == SuppressionState.INHIBITED) {
            return BridgeOutcome.IGNORED_SUPPRESSED;
        }

        AlertIntake intake = alertIntakeProvider == null ? null : alertIntakeProvider.getIfAvailable();
        if (intake == null) {
            return BridgeOutcome.NO_INTAKE_CONFIGURED;
        }

        Map<String, String> scope = buildScope(event);
        String sourceKey = event.source().sourceKey();
        String alertName = event.alert().name();

        if (event.eventType() == AlertEventType.ALERT_FIRING) {
            Map<String, Object> alertBody = buildAlertDetails(event);
            intake.receive(tenantId, sourceKey, alertName, scope, alertBody, autoRun, cooldown);
            return BridgeOutcome.FORWARDED_FIRING;
        }
        if (event.eventType() == AlertEventType.ALERT_RESOLVED) {
            intake.resolved(tenantId, sourceKey, alertName, scope,
                    "AMIS ALERT_RESOLVED (eventId=" + event.eventId() + ", seq=" + event.instanceSeq() + ")");
            return BridgeOutcome.FORWARDED_RESOLVED;
        }
        return BridgeOutcome.IGNORED_EVENT_TYPE;
    }

    private void resyncAuthoritative(String tenantId, String canonicalKey, long incomingSeq) {
        if (store == null) {
            sequenceGuard.syncFromAuthoritative(tenantId, canonicalKey, incomingSeq);
            return;
        }
        Optional<AlertInstance> auth = store.findAlertInstanceByCanonicalKey(tenantId, canonicalKey);
        long synced = auth.map(AlertInstance::instanceSeq).orElse(incomingSeq);
        sequenceGuard.syncFromAuthoritative(tenantId, canonicalKey, Math.max(synced, incomingSeq));
    }

    private static Map<String, String> buildScope(AlertEvent event) {
        Map<String, String> scope = new LinkedHashMap<>();
        putIfPresent(scope, "canonicalKey", event.alert().canonicalKey());
        putIfPresent(scope, "source", event.source().sourceKey());
        putIfPresent(scope, "environment", event.source().environment());
        if (event.resource() != null) {
            putIfPresent(scope, "application", event.resource().application());
            putIfPresent(scope, "cluster", event.resource().cluster());
            putIfPresent(scope, "namespace", event.resource().namespace());
            putIfPresent(scope, "instance", event.resource().instance());
        }
        return scope;
    }

    private static Map<String, Object> buildAlertDetails(AlertEvent event) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("eventId", event.eventId());
        details.put("cycleId", event.alert().cycleId());
        details.put("instanceSeq", event.instanceSeq());
        details.put("severity", event.alert().severityNormalized().name());
        details.put("severityRaw", event.alert().severityRaw());
        if (event.description() != null) {
            if (event.description().summary() != null) {
                details.put("summary", event.description().summary());
            }
            if (event.description().details() != null) {
                details.put("details", event.description().details());
            }
        }
        if (event.provenance() != null) {
            details.put("origin", event.provenance().origin().name());
            details.put("reconciliation", event.provenance().reconciliation().name());
            details.put("parserId", event.provenance().parserId());
        }
        details.put("labels", event.labels());
        details.put("annotations", event.annotations());
        return details;
    }

    private static void putIfPresent(Map<String, String> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value.trim());
        }
    }
}
