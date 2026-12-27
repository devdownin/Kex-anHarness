// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.re2j.Matcher;
import com.google.re2j.Pattern;
import com.kex.agent.amis.AmisModels.DeclarativeParserDefinition;
import com.kex.agent.amis.AmisModels.DslTransformStep;
import com.kex.agent.amis.AmisModels.ExtractedAlert;
import com.kex.agent.amis.AmisModels.FieldMapping;
import com.kex.agent.amis.AmisModels.FormatType;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.ParseStatus;
import com.kex.agent.amis.AmisModels.ParserSupportResult;
import com.kex.agent.amis.AmisModels.QuarantineReason;
import com.kex.agent.amis.AmisModels.RejectedItem;

/**
 * Compilateur et exécuteur du DSL déclaratif sûr AMIS (§8.3) :
 * <ul>
 *   <li>zéro exécution de code (aucun SpEL, Groovy, JS ni filtre-script) ;</li>
 *   <li>extraction en lecture seule par JSON Pointer RFC 6901 ;</li>
 *   <li>transformations strictement limitées à la liste blanche fermée ({@code trim},
 *       {@code lowercase}, {@code uppercase}, {@code iso8601_parse}, {@code epoch_ms_parse},
 *       {@code map_lookup}, {@code coalesce}, {@code regex_extract}) ;</li>
 *   <li>{@code regex_extract} exécuté exclusivement sur <strong>RE2/J</strong> (temps linéaire,
 *       immunisé contre ReDoS), avec longueur de motif {@code <= 256} et entrée bornée à 4 096
 *       caractères.</li>
 * </ul>
 */
public final class DeclarativeParserDsl {

    public static final int MAX_REGEX_LENGTH = 256;
    public static final int MAX_REGEX_INPUT_LENGTH = 4096;
    public static final int MAX_TRANSFORMS_PER_FIELD = 8;

    private static final Set<String> ALLOWED_OPS = Set.of(
            "trim", "lowercase", "uppercase", "iso8601_parse",
            "epoch_ms_parse", "map_lookup", "coalesce", "regex_extract");

    private DeclarativeParserDsl() {}

    /** Valide intégralement la définition (fail-closed) et retourne un {@link AlertPayloadParser} pur. */
    public static AlertPayloadParser compile(DeclarativeParserDefinition def) {
        if (def == null) {
            throw new IllegalArgumentException("Définition de parseur déclaratif absente");
        }
        if (def.nameMapping() == null) {
            throw new IllegalArgumentException("nameMapping est obligatoire dans un parseur déclaratif");
        }
        List<JsonPointer> required = new ArrayList<>();
        for (String ptr : def.requiredPointers()) {
            required.add(compilePointer(ptr, "requiredPointers"));
        }
        JsonPointer itemsPtr = isBlank(def.itemsPointer()) ? null : compilePointer(def.itemsPointer(), "itemsPointer");

        CompiledField nameField = compileField(def.nameMapping(), "nameMapping");
        CompiledField statusField = compileField(def.statusMapping(), "statusMapping");
        CompiledField severityField = compileField(def.severityMapping(), "severityMapping");
        CompiledField startsAtField = compileField(def.startsAtMapping(), "startsAtMapping");
        CompiledField endsAtField = compileField(def.endsAtMapping(), "endsAtMapping");
        CompiledField summaryField = compileField(def.summaryMapping(), "summaryMapping");
        CompiledField detailsField = compileField(def.detailsMapping(), "detailsMapping");

        Map<String, JsonPointer> labelPtrs = new LinkedHashMap<>();
        def.labelPointers().forEach((k, v) -> labelPtrs.put(k, compilePointer(v, "labelPointers." + k)));
        Map<String, JsonPointer> annPtrs = new LinkedHashMap<>();
        def.annotationPointers().forEach((k, v) -> annPtrs.put(k, compilePointer(v, "annotationPointers." + k)));

        return new CompiledDeclarativeParser(
                def, required, itemsPtr, nameField, statusField, severityField,
                startsAtField, endsAtField, summaryField, detailsField, labelPtrs, annPtrs);
    }

    private static JsonPointer compilePointer(String raw, String field) {
        if (raw == null) {
            throw new IllegalArgumentException("JSON Pointer null pour " + field);
        }
        String trimmed = raw.trim();
        if (!trimmed.isEmpty() && !trimmed.startsWith("/")) {
            throw new IllegalArgumentException("JSON Pointer RFC 6901 invalide pour " + field
                    + " (doit commencer par '/') : " + raw);
        }
        try {
            return JsonPointer.compile(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("JSON Pointer invalide pour " + field + " : " + raw, ex);
        }
    }

    private static CompiledField compileField(FieldMapping mapping, String field) {
        if (mapping == null) return null;
        JsonPointer ptr = isBlank(mapping.pointer()) ? null : compilePointer(mapping.pointer(), field);
        if (mapping.transforms().size() > MAX_TRANSFORMS_PER_FIELD) {
            throw new IllegalArgumentException("Trop de transformations sur " + field
                    + " (> " + MAX_TRANSFORMS_PER_FIELD + ")");
        }
        List<CompiledStep> steps = new ArrayList<>();
        for (DslTransformStep step : mapping.transforms()) {
            if (step == null || isBlank(step.op())) {
                throw new IllegalArgumentException("Opération DSL vide sur " + field);
            }
            String op = step.op().trim().toLowerCase(Locale.ROOT);
            if (!ALLOWED_OPS.contains(op)) {
                throw new IllegalArgumentException("Transformation DSL hors liste blanche refusée : " + step.op()
                        + " (autorisées : " + ALLOWED_OPS + ")");
            }
            Pattern re2 = null;
            int group = 0;
            if ("regex_extract".equals(op)) {
                if (isBlank(step.regex())) {
                    throw new IllegalArgumentException("regex obligatoire pour regex_extract sur " + field);
                }
                if (step.regex().length() > MAX_REGEX_LENGTH) {
                    throw new IllegalArgumentException("Motif regex trop long (> " + MAX_REGEX_LENGTH + ") sur " + field);
                }
                try {
                    re2 = Pattern.compile(step.regex());
                } catch (RuntimeException ex) {
                    throw new IllegalArgumentException("Motif RE2/J invalide sur " + field + " : " + ex.getMessage(), ex);
                }
                group = step.groupIndex() == null ? (re2.groupCount() >= 1 ? 1 : 0) : step.groupIndex();
                if (group < 0 || group > re2.groupCount()) {
                    throw new IllegalArgumentException("groupIndex hors bornes (" + group + ") sur " + field);
                }
            }
            List<JsonPointer> fallbacks = new ArrayList<>();
            if ("coalesce".equals(op)) {
                for (String fb : step.fallbackPointers()) {
                    fallbacks.add(compilePointer(fb, field + ".coalesce"));
                }
            }
            steps.add(new CompiledStep(op, step.lookup(), step.defaultValue(), re2, group, fallbacks));
        }
        return new CompiledField(ptr, steps, mapping.literal());
    }

    private record CompiledStep(
            String op,
            Map<String, String> lookup,
            String defaultValue,
            Pattern re2Pattern,
            int groupIndex,
            List<JsonPointer> fallbackPointers) {}

    private record CompiledField(JsonPointer pointer, List<CompiledStep> steps, String literal) {

        String evaluate(JsonNode item, JsonNode root) {
            String value = null;
            if (pointer != null) {
                value = readScalar(item, root, pointer);
            } else if (literal != null) {
                value = literal;
            }
            for (CompiledStep step : steps) {
                value = applyStep(value, step, item, root);
            }
            if ((value == null || value.isBlank()) && literal != null) {
                return literal;
            }
            return value;
        }

        private static String applyStep(String current, CompiledStep step, JsonNode item, JsonNode root) {
            return switch (step.op()) {
                case "trim" -> current == null ? null : current.trim();
                case "lowercase" -> current == null ? null : current.toLowerCase(Locale.ROOT);
                case "uppercase" -> current == null ? null : current.toUpperCase(Locale.ROOT);
                case "iso8601_parse" -> {
                    if (isBlank(current)) yield null;
                    try {
                        yield Instant.parse(current.trim()).toString();
                    } catch (Exception ex) {
                        yield null;
                    }
                }
                case "epoch_ms_parse" -> {
                    if (isBlank(current)) yield null;
                    try {
                        long ms = Long.parseLong(current.trim());
                        yield Instant.ofEpochMilli(ms).toString();
                    } catch (Exception ex) {
                        yield null;
                    }
                }
                case "map_lookup" -> {
                    if (current == null) yield step.defaultValue();
                    yield step.lookup().getOrDefault(current,
                            step.lookup().getOrDefault(current.toLowerCase(Locale.ROOT), step.defaultValue()));
                }
                case "coalesce" -> {
                    if (!isBlank(current)) yield current;
                    for (JsonPointer fb : step.fallbackPointers()) {
                        String candidate = readScalar(item, root, fb);
                        if (!isBlank(candidate)) yield candidate;
                    }
                    yield step.defaultValue();
                }
                case "regex_extract" -> {
                    if (isBlank(current)) yield step.defaultValue();
                    String bounded = current.length() > MAX_REGEX_INPUT_LENGTH
                            ? current.substring(0, MAX_REGEX_INPUT_LENGTH) : current;
                    Matcher m = step.re2Pattern().matcher(bounded);
                    if (m.find()) {
                        yield m.group(step.groupIndex());
                    }
                    yield step.defaultValue();
                }
                default -> throw new IllegalStateException("Opération DSL inconnue : " + step.op());
            };
        }
    }

    private static final class CompiledDeclarativeParser implements AlertPayloadParser {
        private final DeclarativeParserDefinition def;
        private final List<JsonPointer> requiredPointers;
        private final JsonPointer itemsPointer;
        private final CompiledField nameField;
        private final CompiledField statusField;
        private final CompiledField severityField;
        private final CompiledField startsAtField;
        private final CompiledField endsAtField;
        private final CompiledField summaryField;
        private final CompiledField detailsField;
        private final Map<String, JsonPointer> labelPointers;
        private final Map<String, JsonPointer> annotationPointers;

        CompiledDeclarativeParser(DeclarativeParserDefinition def, List<JsonPointer> requiredPointers,
                                  JsonPointer itemsPointer, CompiledField nameField, CompiledField statusField,
                                  CompiledField severityField, CompiledField startsAtField, CompiledField endsAtField,
                                  CompiledField summaryField, CompiledField detailsField,
                                  Map<String, JsonPointer> labelPointers, Map<String, JsonPointer> annotationPointers) {
            this.def = def;
            this.requiredPointers = requiredPointers;
            this.itemsPointer = itemsPointer;
            this.nameField = nameField;
            this.statusField = statusField;
            this.severityField = severityField;
            this.startsAtField = startsAtField;
            this.endsAtField = endsAtField;
            this.summaryField = summaryField;
            this.detailsField = detailsField;
            this.labelPointers = labelPointers;
            this.annotationPointers = annotationPointers;
        }

        @Override
        public String parserId() {
            return def.parserId();
        }

        @Override
        public String parserVersion() {
            return def.parserVersion();
        }

        @Override
        public int priority() {
            return def.priority();
        }

        @Override
        public FormatType formatType() {
            return FormatType.CUSTOM_DECLARED_FORMAT;
        }

        @Override
        public ParserSupportResult supports(JsonNode payload, MonitoringSource source) {
            if (payload == null || !payload.isObject()) {
                return ParserSupportResult.no();
            }
            if (!isBlank(def.sourceIdFilter())
                    && (source == null || !def.sourceIdFilter().equals(source.id()))) {
                return ParserSupportResult.no();
            }
            if (!isBlank(def.structureHashFilter())
                    && !def.structureHashFilter().equals(StructureHash.compute(payload))) {
                return ParserSupportResult.no();
            }
            List<String> matched = new ArrayList<>();
            if (itemsPointer != null) {
                JsonNode arr = payload.at(itemsPointer);
                if (!arr.isArray()) return ParserSupportResult.no();
                matched.add("itemsPointer:" + def.itemsPointer());
            }
            for (int i = 0; i < requiredPointers.size(); i++) {
                JsonNode node = payload.at(requiredPointers.get(i));
                if (node == null || node.isMissingNode() || node.isNull()) {
                    return ParserSupportResult.no();
                }
                matched.add("required:" + def.requiredPointers().get(i));
            }
            if (matched.isEmpty() && isBlank(def.structureHashFilter())) {
                // Un parseur sans requiredPointers ni itemsPointer ni structureHash ne doit pas tout capturer
                String probeName = nameField.evaluate(payload, payload);
                if (isBlank(probeName)) return ParserSupportResult.no();
                matched.add("nameMapping_present");
            }
            double confidence = !isBlank(def.structureHashFilter()) ? 0.98 : 0.90;
            return new ParserSupportResult(true, confidence, matched);
        }

        @Override
        public ParseResult parse(JsonNode payload, ParseContext context) {
            if (payload == null || !payload.isObject()) {
                return new ParseResult(ParseStatus.FAILED, List.of(),
                        List.of(new RejectedItem(0, QuarantineReason.SCHEMA_VALIDATION_FAILED,
                                "Racine JSON non objet", null)), List.of());
            }
            List<JsonNode> items = new ArrayList<>();
            if (itemsPointer != null) {
                JsonNode arr = payload.at(itemsPointer);
                if (!arr.isArray()) {
                    return new ParseResult(ParseStatus.FAILED, List.of(),
                            List.of(new RejectedItem(0, QuarantineReason.SCHEMA_VALIDATION_FAILED,
                                    "itemsPointer ne désigne pas un tableau : " + def.itemsPointer(), null)),
                            List.of());
                }
                arr.forEach(items::add);
            } else {
                items.add(payload);
            }

            int maxAlerts = context == null ? 500 : context.maxAlertsPerPayload();
            List<ExtractedAlert> extracted = new ArrayList<>();
            List<RejectedItem> rejected = new ArrayList<>();
            List<String> warnings = new ArrayList<>();

            int index = 0;
            for (JsonNode item : items) {
                if (extracted.size() >= maxAlerts) {
                    rejected.add(new RejectedItem(index, QuarantineReason.ALERT_OVERFLOW,
                            "Plafond max_alerts_per_payload (" + maxAlerts + ") dépassé", null));
                    index++;
                    continue;
                }
                String name = nameField.evaluate(item, payload);
                if (isBlank(name)) {
                    rejected.add(new RejectedItem(index, QuarantineReason.MISSING_REQUIRED_FIELD,
                            "Champ nom d'alerte absent après évaluation DSL", null));
                    index++;
                    continue;
                }
                String status = statusField == null ? "firing" : statusField.evaluate(item, payload);
                String severity = severityField == null ? null : severityField.evaluate(item, payload);
                String startsAt = startsAtField == null ? null : startsAtField.evaluate(item, payload);
                String endsAt = endsAtField == null ? null : endsAtField.evaluate(item, payload);
                String summary = summaryField == null ? null : summaryField.evaluate(item, payload);
                String details = detailsField == null ? null : detailsField.evaluate(item, payload);

                Map<String, String> labels = new LinkedHashMap<>();
                labels.put("alertname", name);
                labelPointers.forEach((k, ptr) -> {
                    String val = readScalar(item, payload, ptr);
                    if (!isBlank(val)) labels.put(k, val);
                });
                Map<String, String> annotations = new LinkedHashMap<>();
                annotationPointers.forEach((k, ptr) -> {
                    String val = readScalar(item, payload, ptr);
                    if (!isBlank(val)) annotations.put(k, val);
                });

                boolean watchdog = context != null && context.source() != null
                        && context.source().watchdogAlertName() != null
                        && context.source().watchdogAlertName().equals(name);

                extracted.add(new ExtractedAlert(
                        name, status, severity, null, null, null, null, null,
                        startsAt, endsAt, summary, details, labels, annotations, Map.of(), watchdog));
                index++;
            }

            ParseStatus parseStatus;
            if (extracted.isEmpty() && !rejected.isEmpty()) {
                parseStatus = ParseStatus.FAILED;
            } else if (!rejected.isEmpty()) {
                parseStatus = ParseStatus.PARTIAL;
            } else {
                parseStatus = ParseStatus.SUCCESS;
            }
            return new ParseResult(parseStatus, extracted, rejected, warnings);
        }
    }

    private static String readScalar(JsonNode item, JsonNode root, JsonPointer ptr) {
        JsonNode node = item == null ? null : item.at(ptr);
        if ((node == null || node.isMissingNode() || node.isNull()) && root != null && root != item) {
            node = root.at(ptr);
        }
        if (node == null || node.isMissingNode() || node.isNull() || node.isContainerNode()) {
            return null;
        }
        return node.asText();
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
