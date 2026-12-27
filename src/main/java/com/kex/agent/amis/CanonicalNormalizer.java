// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import com.kex.agent.amis.AmisModels.AlertDescription;
import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.AlertEventType;
import com.kex.agent.amis.AmisModels.AlertPayload;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.ExtractedAlert;
import com.kex.agent.amis.AmisModels.MappingConfidence;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.Provenance;
import com.kex.agent.amis.AmisModels.RawNotification;
import com.kex.agent.amis.AmisModels.ReconciliationState;
import com.kex.agent.amis.AmisModels.ResourceRef;
import com.kex.agent.amis.AmisModels.Severity;
import com.kex.agent.amis.AmisModels.SourceRef;
import com.kex.agent.amis.AmisModels.SuppressionState;
import com.kex.agent.tools.ToolOutputScrubber;

/**
 * Normalisateur canonique ARGOS v3.0 (§5.5 & §9) :
 * <ul>
 *   <li>calcule {@code canonicalKey} en excluant {@code ignored_labels} et en normalisant les
 *       {@code external_labels} entre Push et Pull ;</li>
 *   <li>convertit la date zéro Go {@code 0001-01-01T00:00:00Z} (et toute date {@code <= epoch}) en
 *       {@code null} ;</li>
 *   <li>normalise la sévérité sans jamais inventer {@code INFO} (inconnu -> {@code UNKNOWN}) ;</li>
 *   <li>détecte les dérives d'horloge ({@code CLOCK_SKEW}) et plafonne labels/annotations
 *       ({@code LABELS_TRUNCATED}) ;</li>
 *   <li>masque les secrets et paramètres d'URL ({@code url_query_secret}) via
 *       {@link ToolOutputScrubber}.</li>
 * </ul>
 */
public final class CanonicalNormalizer {

    public static final String SCHEMA_VERSION = "3.0";
    public static final String NORMALIZER_VERSION = "3.0.0";

    public record NormalizedAlert(
            String canonicalKey,
            AlertStatus status,
            SuppressionState suppression,
            Severity severityNormalized,
            String severityRaw,
            Instant startsAt,
            Instant endsAt,
            Instant occurredAt,
            ResourceRef resource,
            AlertDescription description,
            Map<String, String> labels,
            Map<String, String> annotations,
            String generatorUrl,
            String externalUrl,
            List<String> scrubbedFields,
            List<String> warnings,
            ExtractedAlert raw) {}

    private final AmisProperties properties;
    private final ToolOutputScrubber scrubber;

    public CanonicalNormalizer(AmisProperties properties, ToolOutputScrubber scrubber) {
        this.properties = properties;
        this.scrubber = scrubber == null ? new ToolOutputScrubber() : scrubber;
    }

    /**
     * Calcule la clé canonique déterministe (§5.5) :
     * {@code sha256:<hex(tenantId | dedupScope | alertname | sorted(labels_normalisés))>}.
     * Côté Push, les {@code externalLabels} (de la source ou du Prometheus lié) sont retirés s'ils
     * coïncident afin d'obtenir exactement la même clé qu'en Pull {@code /api/v1/alerts}.
     */
    public static String computeCanonicalKey(String tenantId, String dedupScope, String alertName,
                                             Map<String, String> labels, List<String> ignoredLabels,
                                             Map<String, String> externalLabels, EventOrigin origin) {
        Set<String> ignored = ignoredLabels == null ? Set.of() : Set.copyOf(ignoredLabels);
        boolean stripExternal = origin == EventOrigin.ALERTMANAGER_PUSH || origin == EventOrigin.REPLAY;
        TreeMap<String, String> normalized = new TreeMap<>();
        if (labels != null) {
            labels.forEach((k, v) -> {
                if (k == null || k.isBlank() || v == null) return;
                if ("alertname".equals(k) || ignored.contains(k)) return;
                if (stripExternal && externalLabels != null && v.equals(externalLabels.get(k))) {
                    return;
                }
                normalized.put(k, v);
            });
        }
        StringBuilder sb = new StringBuilder();
        sb.append(tenantId).append('|').append(dedupScope).append('|').append(alertName).append('|');
        normalized.forEach((k, v) -> sb.append(k).append('=').append(v).append(';'));
        return "sha256:" + AmisSecretStore.sha256Hex(sb.toString());
    }

    public NormalizedAlert normalize(MonitoringSource source, Map<String, String> linkedExternalLabels,
                                     ExtractedAlert extracted, Instant receivedAt, EventOrigin origin) {
        List<String> warnings = new ArrayList<>();
        Set<String> scrubbedFields = new LinkedHashSet<>();

        Map<String, String> combinedExternal = new LinkedHashMap<>();
        if (linkedExternalLabels != null) combinedExternal.putAll(linkedExternalLabels);
        if (source.externalLabels() != null) combinedExternal.putAll(source.externalLabels());

        String canonicalKey = computeCanonicalKey(source.tenantId(), source.dedupScope(), extracted.name(),
                extracted.labels(), source.ignoredLabels(), combinedExternal, origin);

        AlertStatus status = normalizeStatus(extracted.statusRaw());
        Severity severity = normalizeSeverity(extracted.severityRaw());
        Instant startsAt = parseInstant(extracted.startsAtRaw(), false, warnings);
        Instant endsAt = parseInstant(extracted.endsAtRaw(), true, warnings);

        Instant rawOccurred = (status == AlertStatus.RESOLVED && endsAt != null) ? endsAt : startsAt;
        Instant occurredAt = resolveOccurredAt(rawOccurred, receivedAt, properties.clockSkewTolerance(), warnings);

        Map<String, String> labels = boundAndScrubMap(extracted.labels(), "labels", scrubbedFields, warnings);
        Map<String, String> annotations = boundAndScrubMap(extracted.annotations(), "annotations",
                scrubbedFields, warnings);

        String generatorUrl = scrubField(extracted.generatorUrl(), "alert.generatorUrl", scrubbedFields);
        String externalUrl = scrubField(extracted.externalUrl(), "source.externalUrl", scrubbedFields);
        String summary = scrubField(extracted.summary(), "description.summary", scrubbedFields);
        String details = scrubField(extracted.details(), "description.details", scrubbedFields);

        ResourceRef resource = mapResource(labels, source.labelsMapping());

        return new NormalizedAlert(
                canonicalKey,
                status,
                origin == EventOrigin.PROMETHEUS_PULL ? SuppressionState.UNKNOWN : SuppressionState.NONE,
                severity,
                extracted.severityRaw(),
                startsAt,
                endsAt,
                occurredAt,
                resource,
                new AlertDescription(summary, details),
                labels,
                annotations,
                generatorUrl,
                externalUrl,
                List.copyOf(scrubbedFields),
                List.copyOf(warnings),
                extracted);
    }

    public AlertEvent buildEvent(MonitoringSource source, RawNotification notification, NormalizedAlert norm,
                                 AlertEventType eventType, String cycleId, long instanceSeq,
                                 String parserId, String parserVersion, EventOrigin origin,
                                 ReconciliationState reconciliation) {
        Set<String> allScrubbed = new LinkedHashSet<>();
        if (notification != null && notification.scrubbedFields() != null) {
            allScrubbed.addAll(notification.scrubbedFields());
        }
        allScrubbed.addAll(norm.scrubbedFields());

        return new AlertEvent(
                UUID.randomUUID().toString(),
                SCHEMA_VERSION,
                eventType,
                source.tenantId(),
                norm.occurredAt(),
                notification == null ? norm.occurredAt() : notification.receivedAt(),
                instanceSeq,
                new SourceRef(
                        source.id(),
                        source.sourceKey(),
                        source.type(),
                        source.environment(),
                        source.site(),
                        norm.raw().receiver(),
                        norm.externalUrl()),
                new AlertPayload(
                        norm.canonicalKey(),
                        cycleId,
                        norm.raw().fingerprint(),
                        norm.raw().groupKey(),
                        norm.raw().name(),
                        norm.status(),
                        norm.suppression(),
                        norm.severityRaw(),
                        norm.severityNormalized(),
                        source.severityMappingId(),
                        norm.startsAt(),
                        norm.endsAt(),
                        norm.generatorUrl()),
                norm.resource(),
                norm.description(),
                norm.labels(),
                norm.annotations(),
                new Provenance(
                        notification == null ? null : notification.id(),
                        notification == null ? null : notification.sha256Raw(),
                        notification == null ? 0 : notification.truncatedBySender(),
                        notification == null ? 0 : notification.overflowCount(),
                        List.copyOf(allScrubbed),
                        parserId,
                        parserVersion,
                        NORMALIZER_VERSION,
                        origin,
                        reconciliation),
                norm.warnings(),
                norm.raw().extensions());
    }

    public static AlertStatus normalizeStatus(String raw) {
        if (raw == null || raw.isBlank()) return AlertStatus.UNKNOWN;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "firing", "active", "open", "triggered", "alerting" -> AlertStatus.FIRING;
            case "resolved", "ok", "closed", "recovered" -> AlertStatus.RESOLVED;
            default -> AlertStatus.UNKNOWN;
        };
    }

    public static Severity normalizeSeverity(String raw) {
        if (raw == null || raw.isBlank()) return Severity.UNKNOWN;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "critical", "crit", "fatal", "p1", "sev1", "emergency" -> Severity.CRITICAL;
            case "high", "error", "major", "p2", "sev2" -> Severity.HIGH;
            case "warning", "warn", "minor", "p3", "sev3" -> Severity.WARNING;
            case "info", "informational", "low", "p4", "sev4" -> Severity.INFO;
            default -> Severity.UNKNOWN;
        };
    }

    /**
     * Convertit une date ISO 8601. Pour {@code endsAt}, toute date {@code <= 1970-01-01T00:00:00Z}
     * (dont la valeur zéro Go {@code 0001-01-01T00:00:00Z} d'Alertmanager) est normalisée à
     * {@code null} (§9.4).
     */
    static Instant parseInstant(String raw, boolean zeroAsNull, List<String> warnings) {
        if (raw == null || raw.isBlank()) return null;
        try {
            Instant parsed = Instant.parse(raw.trim());
            if (zeroAsNull && !parsed.isAfter(Instant.EPOCH)) {
                return null;
            }
            return parsed;
        } catch (DateTimeParseException ex) {
            warnings.add("INVALID_TIMESTAMP:" + raw);
            return null;
        }
    }

    private static Instant resolveOccurredAt(Instant rawOccurred, Instant receivedAt, Duration tolerance,
                                             List<String> warnings) {
        if (rawOccurred == null) {
            return receivedAt;
        }
        if (rawOccurred.isAfter(receivedAt.plus(tolerance))) {
            warnings.add("CLOCK_SKEW");
            return receivedAt;
        }
        return rawOccurred;
    }

    private Map<String, String> boundAndScrubMap(Map<String, String> input, String prefix,
                                                 Set<String> scrubbedFields, List<String> warnings) {
        if (input == null || input.isEmpty()) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        boolean truncated = false;
        int maxCount = properties.maxLabels();
        int maxLen = properties.maxLabelLength();
        for (Map.Entry<String, String> e : input.entrySet()) {
            if (out.size() >= maxCount) {
                truncated = true;
                break;
            }
            String k = e.getKey();
            String v = e.getValue();
            if (k == null) continue;
            if (k.length() > maxLen) {
                k = k.substring(0, maxLen);
                truncated = true;
            }
            String cleanV = v == null ? "" : scrubField(v, prefix + "." + k, scrubbedFields);
            if (cleanV != null && cleanV.length() > maxLen) {
                cleanV = cleanV.substring(0, maxLen);
                truncated = true;
            }
            out.put(k, cleanV == null ? "" : cleanV);
        }
        if (truncated && !warnings.contains("LABELS_TRUNCATED")) {
            warnings.add("LABELS_TRUNCATED");
        }
        return out;
    }

    private String scrubField(String value, String fieldPath, Set<String> scrubbedFields) {
        if (value == null || value.isEmpty()) return value;
        ToolOutputScrubber.Result res = scrubber.scrub(value);
        if (res.scrubbed()) {
            scrubbedFields.add(fieldPath);
        }
        return res.text();
    }

    private static ResourceRef mapResource(Map<String, String> labels, Map<String, List<String>> mapping) {
        if (labels == null || labels.isEmpty()) {
            return new ResourceRef(null, null, null, null, null, null, MappingConfidence.UNMAPPED);
        }
        boolean anyMapped = false;
        boolean anyAmbiguous = false;

        MappedValue app = resolveField(labels, mapping, "application", List.of("app", "application", "service"));
        MappedValue cluster = resolveField(labels, mapping, "cluster", List.of("kafka_cluster", "cluster"));
        MappedValue namespace = resolveField(labels, mapping, "namespace", List.of("namespace", "exported_namespace"));
        MappedValue instance = resolveField(labels, mapping, "instance", List.of("instance", "pod"));
        MappedValue topic = resolveField(labels, mapping, "topic", List.of("topic", "kafka_topic"));
        MappedValue cg = resolveField(labels, mapping, "consumerGroup", List.of("consumergroup", "consumer_group"));

        for (MappedValue mv : List.of(app, cluster, namespace, instance, topic, cg)) {
            if (mv.ambiguous()) anyAmbiguous = true;
            if (mv.value() != null) anyMapped = true;
        }
        MappingConfidence confidence = anyAmbiguous ? MappingConfidence.AMBIGUOUS
                : (anyMapped ? MappingConfidence.EXACT : MappingConfidence.UNMAPPED);
        return new ResourceRef(app.value(), cluster.value(), namespace.value(), instance.value(),
                topic.value(), cg.value(), confidence);
    }

    private record MappedValue(String value, boolean ambiguous) {}

    private static MappedValue resolveField(Map<String, String> labels, Map<String, List<String>> mapping,
                                            String target, List<String> defaults) {
        List<String> candidates = (mapping != null && mapping.containsKey(target) && !mapping.get(target).isEmpty())
                ? mapping.get(target) : defaults;
        Set<String> distinct = new LinkedHashSet<>();
        for (String key : candidates) {
            String val = labels.get(key);
            if (val != null && !val.isBlank()) {
                distinct.add(val.trim());
            }
        }
        if (distinct.isEmpty()) return new MappedValue(null, false);
        if (distinct.size() > 1) return new MappedValue(null, true); // Ambiguïté -> aucun lien forcé (§9.4)
        return new MappedValue(distinct.iterator().next(), false);
    }
}
