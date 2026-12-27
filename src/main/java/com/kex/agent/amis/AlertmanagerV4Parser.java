// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.amis.AmisModels.ExtractedAlert;
import com.kex.agent.amis.AmisModels.FormatType;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.ParseStatus;
import com.kex.agent.amis.AmisModels.ParserSupportResult;
import com.kex.agent.amis.AmisModels.QuarantineReason;
import com.kex.agent.amis.AmisModels.RejectedItem;

/**
 * Parseur natif Alertmanager webhook v4 (§7–§8) :
 * <ul>
 *   <li>tolère les extensions personnalisées (conservées dans {@code extensions}) ;</li>
 *   <li>traite chaque alerte individuellement : une alerte sans {@code alertname} ou à statut
 *       inconnu est mise en quarantaine unitaire sans rejeter le lot ;</li>
 *   <li>détecte les dépassements de {@code maxAlertsPerPayload} ({@code ALERT_OVERFLOW}) ;</li>
 *   <li>repère le signal {@code Watchdog} configuré sur la source.</li>
 * </ul>
 */
public final class AlertmanagerV4Parser implements AlertPayloadParser {

    public static final String ID = "alertmanager-v4";
    public static final String VERSION = "2.0.0";

    private static final Set<String> KNOWN_ROOT_FIELDS = Set.of(
            "version", "groupKey", "truncatedAlerts", "status", "receiver",
            "groupLabels", "commonLabels", "commonAnnotations", "externalURL", "alerts");

    @Override
    public String parserId() {
        return ID;
    }

    @Override
    public String parserVersion() {
        return VERSION;
    }

    @Override
    public int priority() {
        return 10;
    }

    @Override
    public FormatType formatType() {
        return FormatType.PROMETHEUS_ALERTMANAGER_V4;
    }

    @Override
    public ParserSupportResult supports(JsonNode payload, MonitoringSource source) {
        if (payload == null || !payload.isObject()) return ParserSupportResult.no();
        JsonNode alerts = payload.get("alerts");
        if (alerts == null || !alerts.isArray()) return ParserSupportResult.no();

        List<String> rules = new ArrayList<>();
        rules.add("root.alerts:array");
        JsonNode version = payload.get("version");
        if (version != null && version.isTextual()) {
            if (!"4".equals(version.asText())) {
                return ParserSupportResult.no();
            }
            rules.add("root.version:4");
        }
        boolean hasReceiver = payload.has("receiver") && payload.get("receiver").isTextual();
        boolean hasStatus = payload.has("status") && payload.get("status").isTextual();
        boolean hasGroupKey = payload.has("groupKey") && payload.get("groupKey").isTextual();
        if (hasReceiver) rules.add("root.receiver:string");
        if (hasStatus) rules.add("root.status:string");
        if (hasGroupKey) rules.add("root.groupKey:string");

        if (!hasReceiver && !hasGroupKey && version == null) {
            // Vérifie au moins un élément ressemblant à une alerte Alertmanager.
            if (alerts.isEmpty() || !alerts.get(0).isObject() || !alerts.get(0).has("labels")) {
                return ParserSupportResult.no();
            }
            rules.add("alerts[0].labels:object");
        }
        double confidence = (version != null && hasReceiver && hasStatus) ? 1.0 : 0.90;
        return new ParserSupportResult(true, confidence, rules);
    }

    @Override
    public ParseResult parse(JsonNode payload, ParseContext context) {
        JsonNode alertsNode = payload.path("alerts");
        if (!alertsNode.isArray()) {
            return new ParseResult(ParseStatus.FAILED, List.of(),
                    List.of(new RejectedItem(-1, QuarantineReason.SCHEMA_VALIDATION_FAILED,
                            "Champ alerts absent ou non tableau", null)),
                    List.of());
        }

        String receiver = textOrNull(payload, "receiver");
        String groupKey = textOrNull(payload, "groupKey");
        String externalUrl = textOrNull(payload, "externalURL");
        String rootStatus = textOrNull(payload, "status");
        Map<String, Object> rootExtensions = collectExtensions(payload);

        List<ExtractedAlert> extracted = new ArrayList<>();
        List<RejectedItem> rejected = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        int maxAlerts = context.maxAlertsPerPayload();
        String watchdogName = context.source() == null ? null : context.source().watchdogAlertName();

        int idx = 0;
        for (JsonNode alert : alertsNode) {
            if (idx >= maxAlerts) {
                int overflow = alertsNode.size() - maxAlerts;
                rejected.add(new RejectedItem(idx, QuarantineReason.ALERT_OVERFLOW,
                        overflow + " alerte(s) au-delà du plafond max_alerts_per_payload=" + maxAlerts, null));
                warnings.add("ALERT_OVERFLOW:" + overflow);
                break;
            }
            if (alert == null || !alert.isObject()) {
                rejected.add(new RejectedItem(idx, QuarantineReason.SCHEMA_VALIDATION_FAILED,
                        "Élément d'alerte non objet à l'index " + idx, null));
                idx++;
                continue;
            }
            Map<String, String> labels = stringMap(alert.get("labels"));
            Map<String, String> annotations = stringMap(alert.get("annotations"));
            String fingerprint = textOrNull(alert, "fingerprint");
            String alertName = labels.get("alertname");
            if (alertName == null || alertName.isBlank()) {
                rejected.add(new RejectedItem(idx, QuarantineReason.MISSING_REQUIRED_FIELD,
                        "Label alertname absent à l'index " + idx, fingerprint));
                idx++;
                continue;
            }
            String statusRaw = textOrNull(alert, "status");
            if (statusRaw == null || statusRaw.isBlank()) {
                statusRaw = rootStatus;
            }
            if (statusRaw != null && !"firing".equalsIgnoreCase(statusRaw)
                    && !"resolved".equalsIgnoreCase(statusRaw)) {
                rejected.add(new RejectedItem(idx, QuarantineReason.SCHEMA_VALIDATION_FAILED,
                        "Statut Alertmanager inconnu : " + statusRaw, fingerprint));
                idx++;
                continue;
            }

            String severityRaw = labels.get("severity");
            String summary = annotations.getOrDefault("summary", annotations.get("title"));
            String details = annotations.getOrDefault("description", annotations.get("message"));
            boolean isWatchdog = watchdogName != null && !watchdogName.isBlank()
                    && watchdogName.equals(alertName);

            extracted.add(new ExtractedAlert(
                    alertName.trim(),
                    statusRaw,
                    severityRaw,
                    fingerprint,
                    groupKey,
                    receiver,
                    externalUrl,
                    textOrNull(alert, "generatorURL"),
                    textOrNull(alert, "startsAt"),
                    textOrNull(alert, "endsAt"),
                    summary,
                    details,
                    labels,
                    annotations,
                    rootExtensions,
                    isWatchdog));
            idx++;
        }

        ParseStatus status;
        if (rejected.isEmpty()) {
            status = ParseStatus.SUCCESS;
        } else if (!extracted.isEmpty()) {
            status = ParseStatus.PARTIAL;
        } else {
            status = ParseStatus.FAILED;
        }
        return new ParseResult(status, extracted, rejected, warnings);
    }

    public static boolean hasCustomExtensions(JsonNode payload) {
        if (payload == null || !payload.isObject()) return false;
        Iterator<String> names = payload.fieldNames();
        while (names.hasNext()) {
            if (!KNOWN_ROOT_FIELDS.contains(names.next())) return true;
        }
        return false;
    }

    private static Map<String, Object> collectExtensions(JsonNode payload) {
        Map<String, Object> ext = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = payload.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (!KNOWN_ROOT_FIELDS.contains(e.getKey())) {
                ext.put(e.getKey(), e.getValue().isValueNode() ? e.getValue().asText() : e.getValue().toString());
            }
        }
        return ext;
    }

    private static Map<String, String> stringMap(JsonNode node) {
        if (node == null || !node.isObject()) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = node.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (e.getValue() != null && !e.getValue().isNull()) {
                out.put(e.getKey(), e.getValue().asText());
            }
        }
        return out;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return (v != null && v.isTextual()) ? v.asText() : null;
    }
}
