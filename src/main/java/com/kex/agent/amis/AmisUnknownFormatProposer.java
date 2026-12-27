// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.kex.agent.amis.AmisModels.DeclarativeParserDefinition;
import com.kex.agent.amis.AmisModels.DslTransformStep;
import com.kex.agent.amis.AmisModels.FieldMapping;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.RawNotification;
import com.kex.agent.tools.ToolOutputScrubber;

/**
 * Découverte assistée des formats inconnus en {@code DRAFT} (§19 / §14.3, Lot 5.3) :
 * <ul>
 *   <li>prépare un échantillon structurel anonymisé, nettoyé par {@link ToolOutputScrubber} et
 *       encadré dans {@code <tool_result trust="untrusted">...</tool_result>} (aucun secret) ;</li>
 *   <li>infère un mapping déclaratif strictement en JSON Pointer RFC 6901 + transformations sur
 *       liste blanche ;</li>
 *   <li>valide fail-closed via {@link DeclarativeParserDsl#compile} et persiste <strong>strictement
 *       en état {@code DRAFT}</strong> (jamais {@code ACTIVE}, préservant le principe des quatre
 *       yeux) ;</li>
 *   <li>trace la provenance ({@code provider}, {@code model}, {@code structureHash}) dans le
 *       journal d'audit chaîné AMIS.</li>
 * </ul>
 */
public final class AmisUnknownFormatProposer {

    public static final String PROVIDER = "amis-structural-proposer";
    public static final String MODEL = "deterministic-json-pointer-v1";

    private static final int MAX_SAMPLES = 3;
    private static final int MAX_SAMPLE_DEPTH = 4;
    private static final int MAX_PREVIEW_LEN = 80;

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "secret", "token", "password", "passwd", "pwd", "authorization", "auth",
            "api_key", "apikey", "access_token", "refresh_token", "client_secret",
            "private_key", "cookie", "credential", "credentials", "signature", "sig");

    private static final List<String> ARRAY_CANDIDATES = List.of(
            "alerts", "events", "incidents", "items", "records", "entries", "notifications", "issues");

    private static final List<String> NAME_KEYS = List.of(
            "alertname", "alert_name", "alert", "rulename", "rule_name", "rule",
            "name", "title", "check", "monitor", "metric", "event_type", "subject", "incident_title");

    private static final List<String> STATUS_KEYS = List.of(
            "status", "state", "alert_status", "event_state", "phase", "action", "condition");

    private static final List<String> SEVERITY_KEYS = List.of(
            "severity", "level", "priority", "criticality", "impact", "urgency", "sev");

    private static final List<String> STARTS_AT_KEYS = List.of(
            "startsat", "starts_at", "started_at", "triggered_at", "occurred_at",
            "created_at", "timestamp", "time", "ts", "date");

    private static final List<String> ENDS_AT_KEYS = List.of(
            "endsat", "ends_at", "resolved_at", "closed_at", "ended_at");

    private static final List<String> SUMMARY_KEYS = List.of(
            "summary", "message", "msg", "headline", "short_description", "title");

    private static final List<String> DETAILS_KEYS = List.of(
            "description", "details", "detail", "body", "text", "reason", "output", "message");

    private static final Set<String> CONTEXT_LABEL_KEYS = Set.of(
            "service", "application", "app", "env", "environment", "cluster",
            "namespace", "host", "hostname", "instance", "region", "site", "component", "team");

    public record ProposeMappingRequest(String parserId, String parserVersion, Integer priority) {}

    public record ProposedMappingResult(
            DeclarativeParserDefinition draft,
            String anonymizedSample,
            String provider,
            String model,
            int sampleExtractedCount,
            List<String> notes) {

        public ProposedMappingResult {
            notes = notes == null ? List.of() : List.copyOf(notes);
        }
    }

    private record LeafCandidate(String pointer, String keyLower, JsonNode value) {}

    private final AmisStore store;
    private final AmisSecretStore secretStore;
    private final DeclarativeParserService declarativeParsers;
    private final AmisAuditService audit;
    private final ToolOutputScrubber scrubber;
    private final ObjectMapper objectMapper;

    public AmisUnknownFormatProposer(AmisStore store,
                                     AmisSecretStore secretStore,
                                     DeclarativeParserService declarativeParsers,
                                     AmisAuditService audit,
                                     ToolOutputScrubber scrubber,
                                     ObjectMapper objectMapper) {
        this.store = store;
        this.secretStore = secretStore;
        this.declarativeParsers = declarativeParsers;
        this.audit = audit;
        this.scrubber = scrubber;
        this.objectMapper = objectMapper;
    }

    public ProposedMappingResult proposeDraft(String tenantId, String actor, String structureHash,
                                              ProposeMappingRequest req) {
        if (structureHash == null || structureHash.isBlank()) {
            throw new IllegalArgumentException("structureHash obligatoire");
        }
        String hash = structureHash.trim();
        List<RawNotification> samples = store.listNotificationsByStructureHash(tenantId, hash, MAX_SAMPLES);
        if (samples.isEmpty()) {
            throw new NoSuchElementException("Aucune notification trouvée pour structure_hash=" + hash);
        }

        List<JsonNode> parsedPayloads = new ArrayList<>();
        for (RawNotification n : samples) {
            if (n.storedPayload() == null || n.storedPayload().isBlank()) continue;
            try {
                String clear = secretStore.decryptPayload(n.storedPayload());
                JsonNode node = objectMapper.readTree(clear);
                if (node != null && node.isObject()) {
                    parsedPayloads.add(node);
                }
            } catch (Exception ignored) {
                // Ignore un échantillon illisible si d'autres sont disponibles.
            }
        }
        if (parsedPayloads.isEmpty()) {
            throw new IllegalStateException(
                    "Aucun corps JSON exploitable pour structure_hash=" + hash
                            + " (politique METADATA_ONLY ou payload chiffré indisponible)");
        }

        JsonNode primary = parsedPayloads.getFirst();
        String anonymizedSample = buildAnonymizedSample(primary);

        List<String> notes = new ArrayList<>();
        String itemsPointer = detectItemsPointer(primary);
        JsonNode itemNode = primary;
        if (itemsPointer != null) {
            JsonNode arr = primary.at(itemsPointer);
            if (arr.isArray() && !arr.isEmpty() && arr.get(0).isObject()) {
                itemNode = arr.get(0);
                notes.add("Tableau d'alertes détecté à " + itemsPointer);
            } else {
                itemsPointer = null;
            }
        } else {
            notes.add("Payload mono-objet (sans tableau d'alertes racine)");
        }

        List<LeafCandidate> leaves = new ArrayList<>();
        collectLeaves(itemNode, "", 0, leaves);

        FieldMapping nameMapping = pickNameMapping(leaves, notes);
        FieldMapping statusMapping = pickStatusMapping(leaves, notes);
        FieldMapping severityMapping = pickSeverityMapping(leaves, notes);
        FieldMapping startsAtMapping = pickTimestampMapping(leaves, STARTS_AT_KEYS, "startsAt", notes);
        FieldMapping endsAtMapping = pickTimestampMapping(leaves, ENDS_AT_KEYS, "endsAt", notes);
        FieldMapping summaryMapping = pickSimpleTextMapping(leaves, SUMMARY_KEYS);
        FieldMapping detailsMapping = pickSimpleTextMapping(leaves, DETAILS_KEYS);
        Map<String, String> labelPointers = collectLabelPointers(itemNode, leaves);
        List<String> requiredPointers = collectRequiredPointers(primary, itemsPointer, nameMapping);

        String hashPrefix = hash.length() > 12 ? hash.substring(0, 12) : hash;
        String parserId = (req != null && req.parserId() != null && !req.parserId().isBlank())
                ? req.parserId().trim()
                : "proposed-" + hashPrefix;
        String parserVersion = (req != null && req.parserVersion() != null && !req.parserVersion().isBlank())
                ? req.parserVersion().trim()
                : "1.0.0-draft-" + UUID.randomUUID().toString().substring(0, 6);
        int priority = (req != null && req.priority() != null)
                ? req.priority() : DeclarativeParserService.DEFAULT_DECLARATIVE_PRIORITY;

        DeclarativeParserService.CreateDeclarativeParserCommand cmd =
                new DeclarativeParserService.CreateDeclarativeParserCommand(
                        parserId,
                        parserVersion,
                        priority,
                        null,
                        hash,
                        requiredPointers,
                        itemsPointer,
                        nameMapping,
                        statusMapping,
                        severityMapping,
                        startsAtMapping,
                        endsAtMapping,
                        summaryMapping,
                        detailsMapping,
                        labelPointers,
                        Map.of());

        // Validation fail-closed + persistance strictement en DRAFT (principe des 4 yeux préservé).
        DeclarativeParserDefinition draft = declarativeParsers.createDraft(tenantId, actor, cmd);

        AlertPayloadParser compiled = DeclarativeParserDsl.compile(draft);
        ParseResult dryRun = compiled.parse(primary, new AlertPayloadParser.ParseContext(null, 500));
        int extractedCount = dryRun.extracted().size();
        notes.add("Vérification à blanc sur l'échantillon principal : status="
                + dryRun.status() + ", alertes extraites=" + extractedCount);
        notes.add("Parseur créé en état DRAFT uniquement : passage TESTED -> SHADOW -> ACTIVE requis par un second administrateur.");

        audit.record(tenantId, actor, "PARSER_MAPPING_PROPOSED", "DECLARATIVE_PARSER", draft.id(),
                "structure_hash=" + hash,
                "provider=" + PROVIDER + ",model=" + MODEL + ",parser=" + draft.parserId()
                        + "@" + draft.parserVersion() + ",extracted=" + extractedCount);

        return new ProposedMappingResult(draft, anonymizedSample, PROVIDER, MODEL, extractedCount, notes);
    }

    /**
     * Produit un échantillon structurel anonymisé, nettoyé des secrets/PII et encadré par la
     * frontière anti-injection de prompt {@code <tool_result trust="untrusted">}.
     */
    String buildAnonymizedSample(JsonNode root) {
        JsonNode sanitized = sanitizeNode(root, 0);
        try {
            String pretty = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(sanitized);
            String scrubbed = scrubber.scrub(pretty).text();
            return "<tool_result trust=\"untrusted\">\n" + scrubbed + "\n</tool_result>";
        } catch (Exception ex) {
            return "<tool_result trust=\"untrusted\">\n{}\n</tool_result>";
        }
    }

    private JsonNode sanitizeNode(JsonNode node, int depth) {
        if (node == null || node.isNull()) return node;
        if (depth >= MAX_SAMPLE_DEPTH) {
            return TextNode.valueOf("[...]");
        }
        if (node.isObject()) {
            ObjectNode out = objectMapper.createObjectNode();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> e = fields.next();
                String key = e.getKey();
                if (isSensitiveKey(key)) {
                    out.put(key, "[MASQUÉ:key]");
                } else {
                    out.set(key, sanitizeNode(e.getValue(), depth + 1));
                }
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = objectMapper.createArrayNode();
            int limit = Math.min(2, node.size());
            for (int i = 0; i < limit; i++) {
                out.add(sanitizeNode(node.get(i), depth + 1));
            }
            return out;
        }
        if (node.isTextual()) {
            String raw = scrubber.scrub(node.asText()).text();
            if (raw.length() > MAX_PREVIEW_LEN) {
                raw = raw.substring(0, MAX_PREVIEW_LEN) + "…";
            }
            return TextNode.valueOf(raw);
        }
        return node;
    }

    private static String detectItemsPointer(JsonNode root) {
        if (!root.isObject()) return null;
        for (String key : ARRAY_CANDIDATES) {
            JsonNode child = root.get(key);
            if (child != null && child.isArray() && !child.isEmpty() && child.get(0).isObject()) {
                return "/" + escapePointerToken(key);
            }
        }
        Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> e = fields.next();
            if (e.getValue().isArray() && !e.getValue().isEmpty() && e.getValue().get(0).isObject()) {
                return "/" + escapePointerToken(e.getKey());
            }
        }
        return null;
    }

    private static void collectLeaves(JsonNode node, String prefix, int depth, List<LeafCandidate> out) {
        if (node == null || depth > 3) return;
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                if (isSensitiveKey(e.getKey())) continue;
                String ptr = prefix + "/" + escapePointerToken(e.getKey());
                JsonNode val = e.getValue();
                if (val.isValueNode() && !val.isNull()) {
                    out.add(new LeafCandidate(ptr, e.getKey().toLowerCase(Locale.ROOT), val));
                } else if (val.isObject()) {
                    collectLeaves(val, ptr, depth + 1, out);
                }
            }
        }
    }

    private static FieldMapping pickNameMapping(List<LeafCandidate> leaves, List<String> notes) {
        LeafCandidate matched = findByKeys(leaves, NAME_KEYS);
        if (matched != null) {
            notes.add("Nom d'alerte mappé depuis " + matched.pointer());
            return field(matched.pointer(), List.of(step("trim")));
        }
        for (LeafCandidate c : leaves) {
            if (c.value().isTextual() && !c.value().asText().isBlank()) {
                notes.add("Nom d'alerte (repli premier champ texte) mappé depuis " + c.pointer());
                return field(c.pointer(), List.of(step("trim")));
            }
        }
        throw new IllegalStateException("Impossible d'inférer un champ texte pour nameMapping");
    }

    private static FieldMapping pickStatusMapping(List<LeafCandidate> leaves, List<String> notes) {
        LeafCandidate matched = findByKeys(leaves, STATUS_KEYS);
        if (matched == null) {
            return null;
        }
        List<DslTransformStep> steps = new ArrayList<>();
        steps.add(step("trim"));
        steps.add(step("lowercase"));
        String sampleVal = matched.value().asText("").trim().toLowerCase(Locale.ROOT);
        if (Set.of("triggered", "open", "down", "problem", "alert", "ok", "closed", "up", "recovered")
                .contains(sampleVal)) {
            Map<String, String> lookup = new LinkedHashMap<>();
            lookup.put("triggered", "firing");
            lookup.put("open", "firing");
            lookup.put("down", "firing");
            lookup.put("problem", "firing");
            lookup.put("alert", "firing");
            lookup.put("ok", "resolved");
            lookup.put("closed", "resolved");
            lookup.put("up", "resolved");
            lookup.put("recovered", "resolved");
            steps.add(mapLookupStep(lookup, sampleVal));
        }
        notes.add("Statut mappé depuis " + matched.pointer());
        return field(matched.pointer(), steps);
    }

    private static FieldMapping pickSeverityMapping(List<LeafCandidate> leaves, List<String> notes) {
        LeafCandidate matched = findByKeys(leaves, SEVERITY_KEYS);
        if (matched == null) return null;
        notes.add("Sévérité mappée depuis " + matched.pointer());
        return field(matched.pointer(), List.of(step("trim"), step("lowercase")));
    }

    private static FieldMapping pickTimestampMapping(List<LeafCandidate> leaves, List<String> keys,
                                                     String fieldLabel, List<String> notes) {
        LeafCandidate matched = findByKeys(leaves, keys);
        if (matched == null) return null;
        List<DslTransformStep> steps = new ArrayList<>();
        if (matched.value().isNumber() && matched.value().asLong() > 1_000_000_000_000L) {
            steps.add(step("epoch_ms_parse"));
        } else if (matched.value().isTextual() && matched.value().asText().contains("T")) {
            steps.add(step("iso8601_parse"));
        } else {
            steps.add(step("trim"));
        }
        notes.add("Horodatage " + fieldLabel + " mappé depuis " + matched.pointer());
        return field(matched.pointer(), steps);
    }

    private static FieldMapping pickSimpleTextMapping(List<LeafCandidate> leaves, List<String> keys) {
        LeafCandidate matched = findByKeys(leaves, keys);
        return matched == null ? null : field(matched.pointer(), List.of(step("trim")));
    }

    private static FieldMapping field(String pointer, List<DslTransformStep> steps) {
        return new FieldMapping(pointer, steps, null);
    }

    private static DslTransformStep step(String op) {
        return new DslTransformStep(op, Map.of(), null, null, null, List.of());
    }

    private static DslTransformStep mapLookupStep(Map<String, String> lookup, String defaultValue) {
        return new DslTransformStep("map_lookup", lookup, defaultValue, null, null, List.of());
    }

    private static Map<String, String> collectLabelPointers(JsonNode itemNode, List<LeafCandidate> leaves) {
        Map<String, String> labels = new LinkedHashMap<>();
        for (String container : List.of("labels", "tags")) {
            JsonNode obj = itemNode.get(container);
            if (obj != null && obj.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> it = obj.fields();
                while (it.hasNext() && labels.size() < 16) {
                    Map.Entry<String, JsonNode> e = it.next();
                    if (!isSensitiveKey(e.getKey()) && e.getValue().isValueNode() && !e.getValue().isNull()) {
                        labels.put(e.getKey(), "/" + container + "/" + escapePointerToken(e.getKey()));
                    }
                }
            }
        }
        for (LeafCandidate c : leaves) {
            if (labels.size() >= 16) break;
            if (CONTEXT_LABEL_KEYS.contains(c.keyLower()) && !labels.containsKey(c.keyLower())) {
                labels.put(c.keyLower(), c.pointer());
            }
        }
        return labels;
    }

    private static List<String> collectRequiredPointers(JsonNode root, String itemsPointer, FieldMapping nameMapping) {
        Set<String> required = new LinkedHashSet<>();
        if (itemsPointer != null) {
            required.add(itemsPointer);
        } else if (nameMapping != null && nameMapping.pointer() != null) {
            required.add(nameMapping.pointer());
        }
        Iterator<String> names = root.fieldNames();
        while (names.hasNext() && required.size() < 3) {
            String key = names.next();
            if (!isSensitiveKey(key)) {
                required.add("/" + escapePointerToken(key));
            }
        }
        return List.copyOf(required);
    }

    private static LeafCandidate findByKeys(List<LeafCandidate> leaves, List<String> preferredKeys) {
        for (String key : preferredKeys) {
            for (LeafCandidate c : leaves) {
                if (c.keyLower().equals(key)) {
                    return c;
                }
            }
        }
        return null;
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) return false;
        String lower = key.toLowerCase(Locale.ROOT);
        if (SENSITIVE_KEYS.contains(lower)) return true;
        return lower.contains("secret") || lower.contains("token")
                || lower.contains("password") || lower.contains("apikey")
                || lower.contains("api_key") || lower.contains("private_key");
    }

    private static String escapePointerToken(String token) {
        return token.replace("~", "~0").replace("/", "~1");
    }
}
