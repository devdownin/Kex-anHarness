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
 * Parseur générique prudent (§8.2–§8.3) : n'accepte un JSON externe non-Alertmanager que lorsque
 * son nom d'alerte et son statut sont explicitement établis, sans jamais deviner. Tous les champs
 * non reconnus sont conservés intacts dans {@code extensions}.
 */
public final class GenericAlertParser implements AlertPayloadParser {

    public static final String ID = "generic-json";
    public static final String VERSION = "1.0.0";

    private static final Set<String> NAME_KEYS = Set.of("alertName", "alert_name", "alertname", "ruleName");
    private static final Set<String> STATUS_KEYS = Set.of("status", "state");
    private static final Set<String> KNOWN_KEYS = Set.of(
            "alertName", "alert_name", "alertname", "ruleName", "status", "state",
            "severity", "level", "fingerprint", "id", "startsAt", "starts_at", "timestamp",
            "endsAt", "ends_at", "summary", "title", "description", "details", "message",
            "labels", "tags", "annotations", "generatorUrl", "url");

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
        return 100;
    }

    @Override
    public FormatType formatType() {
        return FormatType.GENERIC_ALERT_JSON;
    }

    @Override
    public ParserSupportResult supports(JsonNode payload, MonitoringSource source) {
        if (payload == null || !payload.isObject()) return ParserSupportResult.no();
        String name = firstText(payload, NAME_KEYS);
        String status = firstText(payload, STATUS_KEYS);
        if (name == null || name.isBlank() || status == null || status.isBlank()) {
            return ParserSupportResult.no();
        }
        List<String> rules = List.of("root.alertName:string", "root.status:string");
        return new ParserSupportResult(true, 0.75, rules);
    }

    @Override
    public ParseResult parse(JsonNode payload, ParseContext context) {
        String name = firstText(payload, NAME_KEYS);
        String statusRaw = firstText(payload, STATUS_KEYS);
        if (name == null || name.isBlank()) {
            return new ParseResult(ParseStatus.FAILED, List.of(),
                    List.of(new RejectedItem(0, QuarantineReason.MISSING_REQUIRED_FIELD,
                            "Nom d'alerte absent du payload générique", null)),
                    List.of());
        }
        String severityRaw = firstText(payload, Set.of("severity", "level"));
        String fingerprint = firstText(payload, Set.of("fingerprint", "id"));
        String startsAt = firstText(payload, Set.of("startsAt", "starts_at", "timestamp"));
        String endsAt = firstText(payload, Set.of("endsAt", "ends_at"));
        String summary = firstText(payload, Set.of("summary", "title"));
        String details = firstText(payload, Set.of("description", "details", "message"));
        String generatorUrl = firstText(payload, Set.of("generatorUrl", "url"));

        Map<String, String> labels = new LinkedHashMap<>();
        labels.putAll(extractStringMap(payload.get("labels")));
        labels.putAll(extractStringMap(payload.get("tags")));
        labels.putIfAbsent("alertname", name.trim());
        Map<String, String> annotations = extractStringMap(payload.get("annotations"));

        Map<String, Object> extensions = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = payload.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (!KNOWN_KEYS.contains(e.getKey())) {
                extensions.put(e.getKey(), e.getValue().isValueNode() ? e.getValue().asText() : e.getValue().toString());
            }
        }
        String watchdogName = context.source() == null ? null : context.source().watchdogAlertName();
        boolean isWatchdog = watchdogName != null && !watchdogName.isBlank() && watchdogName.equals(name.trim());

        List<ExtractedAlert> extracted = new ArrayList<>();
        extracted.add(new ExtractedAlert(
                name.trim(), statusRaw, severityRaw, fingerprint, null, null, null, generatorUrl,
                startsAt, endsAt, summary, details, labels, annotations, extensions, isWatchdog));
        return new ParseResult(ParseStatus.SUCCESS, extracted, List.of(), List.of());
    }

    private static String firstText(JsonNode node, Set<String> keys) {
        for (String key : keys) {
            JsonNode v = node.get(key);
            if (v != null && v.isTextual() && !v.asText().isBlank()) {
                return v.asText();
            }
        }
        return null;
    }

    private static Map<String, String> extractStringMap(JsonNode node) {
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
}
