// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.amis.AmisModels.DetectionResult;
import com.kex.agent.amis.AmisModels.FormatType;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.ParserSupportResult;

/**
 * Registre déterministe des parseurs AMIS (§7 & §8.2) :
 * <ol>
 *   <li>parseur épinglé sur la source ({@code pinnedParserId} / {@code pinnedParserVersion}) ;</li>
 *   <li>parseurs triés par priorité croissante ;</li>
 *   <li>si deux parseurs de même priorité déclarent une compatibilité équivalente, retourne un
 *       statut {@code ambiguous = true} pour mise en quarantaine {@code AMBIGUOUS_PARSER} ;</li>
 *   <li>si aucun parseur ne convient, classe {@code UNKNOWN_JSON} avec {@code structure_hash}.</li>
 * </ol>
 */
public final class ParserRegistry {

    public static final String DETECTOR_VERSION = "3.0.0";

    public record ParserInfo(String parserId, String parserVersion, int priority, FormatType formatType) {}

    public record Resolution(
            DetectionResult detection,
            Optional<AlertPayloadParser> parser,
            boolean ambiguous,
            List<String> attemptedParsers) {}

    private final List<AlertPayloadParser> parsers;

    public ParserRegistry(List<AlertPayloadParser> parsers) {
        this.parsers = parsers.stream()
                .sorted(Comparator.comparingInt(AlertPayloadParser::priority)
                        .thenComparing(AlertPayloadParser::parserId))
                .toList();
    }

    public List<ParserInfo> listParsers() {
        return parsers.stream()
                .map(p -> new ParserInfo(p.parserId(), p.parserVersion(), p.priority(), p.formatType()))
                .toList();
    }

    public Optional<AlertPayloadParser> findById(String parserId) {
        return parsers.stream().filter(p -> p.parserId().equals(parserId)).findFirst();
    }

    public Resolution resolve(JsonNode payload, MonitoringSource source) {
        return resolve(payload, source, List.of());
    }

    public Resolution resolve(JsonNode payload, MonitoringSource source, List<AlertPayloadParser> extraActiveParsers) {
        List<AlertPayloadParser> all = (extraActiveParsers == null || extraActiveParsers.isEmpty())
                ? parsers
                : java.util.stream.Stream.concat(parsers.stream(), extraActiveParsers.stream())
                        .sorted(Comparator.comparingInt(AlertPayloadParser::priority)
                                .thenComparing(AlertPayloadParser::parserId))
                        .toList();

        String structureHash = StructureHash.compute(payload);
        List<String> attempted = new ArrayList<>();

        // 1. Parseur épinglé sur la source.
        if (source != null && source.pinnedParserId() != null && !source.pinnedParserId().isBlank()) {
            Optional<AlertPayloadParser> pinned = all.stream()
                    .filter(p -> p.parserId().equals(source.pinnedParserId())
                            && (source.pinnedParserVersion() == null || source.pinnedParserVersion().isBlank()
                                    || p.parserVersion().equals(source.pinnedParserVersion())))
                    .findFirst();
            if (pinned.isPresent()) {
                AlertPayloadParser p = pinned.get();
                attempted.add(p.parserId() + "@" + p.parserVersion());
                ParserSupportResult support = p.supports(payload, source);
                FormatType fmt = refineFormat(p, payload);
                DetectionResult det = new DetectionResult(fmt, schemaVersionOf(payload),
                        support.supported() ? support.confidence() : 1.0, DETECTOR_VERSION,
                        support.matchedRules(),
                        support.supported() ? List.of() : List.of("PINNED_PARSER_FORCED"),
                        structureHash);
                return new Resolution(det, Optional.of(p), false, attempted);
            }
        }

        // 2. Sélection par priorité déterministe avec détection d'ambiguïté.
        Integer bestPriority = null;
        double bestConfidence = -1.0;
        List<AlertPayloadParser> winners = new ArrayList<>();
        ParserSupportResult winningSupport = null;

        for (AlertPayloadParser p : all) {
            if (bestPriority != null && p.priority() > bestPriority) {
                break;
            }
            attempted.add(p.parserId() + "@" + p.parserVersion());
            ParserSupportResult support = p.supports(payload, source);
            if (!support.supported()) {
                continue;
            }
            if (bestPriority == null || p.priority() < bestPriority) {
                bestPriority = p.priority();
                bestConfidence = support.confidence();
                winners.clear();
                winners.add(p);
                winningSupport = support;
            } else if (Double.compare(support.confidence(), bestConfidence) > 0) {
                bestConfidence = support.confidence();
                winners.clear();
                winners.add(p);
                winningSupport = support;
            } else if (Double.compare(support.confidence(), bestConfidence) == 0) {
                winners.add(p);
            }
        }

        if (winners.size() > 1) {
            List<String> names = winners.stream().map(AlertPayloadParser::parserId).toList();
            DetectionResult det = new DetectionResult(FormatType.PARTIALLY_RECOGNIZED, schemaVersionOf(payload),
                    bestConfidence, DETECTOR_VERSION, List.of(),
                    List.of("AMBIGUOUS_PARSER:" + String.join(",", names)), structureHash);
            return new Resolution(det, Optional.empty(), true, attempted);
        }

        if (winners.size() == 1) {
            AlertPayloadParser winner = winners.get(0);
            FormatType fmt = refineFormat(winner, payload);
            DetectionResult det = new DetectionResult(fmt, schemaVersionOf(payload),
                    winningSupport.confidence(), DETECTOR_VERSION, winningSupport.matchedRules(),
                    List.of(), structureHash);
            return new Resolution(det, Optional.of(winner), false, attempted);
        }

        DetectionResult unknown = new DetectionResult(FormatType.UNKNOWN_JSON, null, 0.0,
                DETECTOR_VERSION, List.of(), List.of(), structureHash);
        return new Resolution(unknown, Optional.empty(), false, attempted);
    }

    private static FormatType refineFormat(AlertPayloadParser parser, JsonNode payload) {
        if (parser instanceof AlertmanagerV4Parser && AlertmanagerV4Parser.hasCustomExtensions(payload)) {
            return FormatType.PROMETHEUS_ALERTMANAGER_CUSTOM;
        }
        return parser.formatType();
    }

    private static String schemaVersionOf(JsonNode payload) {
        if (payload != null && payload.isObject() && payload.has("version") && payload.get("version").isTextual()) {
            return payload.get("version").asText();
        }
        return null;
    }
}
