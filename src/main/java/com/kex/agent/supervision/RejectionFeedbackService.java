// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedDeque;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Agrège les refus structurés émis par les opérateurs (console ou Argos Pocket) au format canonique
 * {@code argos-rejection-feedback/v1}.
 *
 * <p>Conserve une fenêtre bornée en mémoire et publie le compteur Micrometer
 * {@code kex.supervision.rejections} tagué par catégorie et capacité, afin d'alimenter le
 * recalibrage d'ENF (Argos Architect) et les contre-exemples DPO (Argos RAG).
 */
@Service
public class RejectionFeedbackService {

    public static final String SCHEMA = "argos-rejection-feedback/v1";
    static final int MAX_ENTRIES = 500;

    public record RecordedRejection(String decisionId, String processId, String capability,
                                    RejectionCategory category, String reason, String actor, Instant at) {
    }

    public record RecalibrationCandidate(String processId, String capability, int count,
                                         String lastReason, Instant lastAt) {
    }

    public record FeedbackSummary(String schema, int totalRejections,
                                  Map<RejectionCategory, Integer> byCategory,
                                  Map<String, Integer> byCapability,
                                  List<RecalibrationCandidate> recalibrationCandidates) {
    }

    private final Clock clock;
    private final MeterRegistry meters;
    private final Deque<RecordedRejection> entries = new ConcurrentLinkedDeque<>();

    @Autowired
    public RejectionFeedbackService(Clock clock, ObjectProvider<MeterRegistry> meters) {
        this(clock, meters == null ? null : meters.getIfAvailable());
    }

    RejectionFeedbackService(Clock clock, MeterRegistry meters) {
        this.clock = clock;
        this.meters = meters;
    }

    public void record(Decision decision, RejectionCategory category, String reason, String actor) {
        if (decision == null) {
            return;
        }
        RejectionCategory effectiveCategory = category == null ? RejectionCategory.OTHER : category;
        String capability = decision.capability() == null ? "UNKNOWN" : decision.capability().name();
        Instant now = clock.instant();
        entries.addFirst(new RecordedRejection(
                decision.id(), decision.processId(), capability, effectiveCategory, reason, actor, now));
        while (entries.size() > MAX_ENTRIES) {
            entries.pollLast();
        }
        if (meters != null) {
            Counter.builder("kex.supervision.rejections")
                    .description("Refus opérateur sur les décisions de supervision, classés par motif")
                    .tag("category", effectiveCategory.name())
                    .tag("capability", capability)
                    .register(meters)
                    .increment();
        }
    }

    public FeedbackSummary summary() {
        List<RecordedRejection> snapshot = List.copyOf(entries);
        Map<RejectionCategory, Integer> byCategory = new EnumMap<>(RejectionCategory.class);
        Map<String, Integer> byCapability = new TreeMap<>();
        Map<String, List<RecordedRejection>> miscalibrated = new LinkedHashMap<>();

        for (RecordedRejection entry : snapshot) {
            byCategory.merge(entry.category(), 1, Integer::sum);
            byCapability.merge(entry.capability(), 1, Integer::sum);
            if (entry.category() == RejectionCategory.THRESHOLD_MISCALIBRATED) {
                String key = (entry.processId() == null ? "" : entry.processId()) + "|" + entry.capability();
                miscalibrated.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
            }
        }

        List<RecalibrationCandidate> candidates = miscalibrated.values().stream()
                .map(group -> {
                    RecordedRejection latest = group.stream()
                            .max(Comparator.comparing(RecordedRejection::at))
                            .orElseThrow();
                    return new RecalibrationCandidate(
                            latest.processId(), latest.capability(), group.size(), latest.reason(), latest.at());
                })
                .sorted(Comparator.comparingInt(RecalibrationCandidate::count).reversed())
                .toList();

        return new FeedbackSummary(
                SCHEMA,
                snapshot.size(),
                Map.copyOf(byCategory),
                Map.copyOf(byCapability),
                candidates);
    }

    public List<RecordedRejection> recent() {
        return List.copyOf(entries);
    }
}
