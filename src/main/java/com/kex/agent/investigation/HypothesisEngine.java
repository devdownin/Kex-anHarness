// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Note les hypothèses de façon déterministe (§5.3, ADR-02). Le modèle propose et cite ; ici on ne lit
 * que les identifiants de preuve qu'il cite, rapprochés des {@link ToolObservation} que le harnais a
 * lui-même enregistrées. Le score que le modèle aurait écrit est ignoré et remplacé.
 *
 * <p>Pondération (paramètre de Phase 1, mesurée sur {@code BENCH-SCN-001}) : {@value #PER_SOURCE} par
 * source distincte à l'appui, deux au plus ; {@value #PER_EXTRA} par preuve supplémentaire, deux au
 * plus ; {@value #RIVAL_REFUTED} quand une hypothèse concurrente est réfutée par une preuve. Une
 * hypothèse qui ne remplit pas toutes les conditions de franchissement reste sous le seuil, quel que
 * soit son total.
 */
public final class HypothesisEngine {

    static final double PER_SOURCE = 0.40;
    static final double PER_EXTRA = 0.05;
    static final double RIVAL_REFUTED = 0.10;
    /** Préfixe qui marque un contrôle manquant comme bloquant : le seul qui interdise de conclure. */
    public static final String BLOCKING = "[bloquant]";

    private final double threshold;

    public HypothesisEngine(double threshold) {
        if (!(threshold > 0.0 && threshold <= 1.0)) {
            throw new IllegalArgumentException("Le seuil de confiance est compris entre 0 (exclu) et 1");
        }
        this.threshold = threshold;
    }

    public double threshold() {
        return threshold;
    }

    /** Une hypothèse notée, et ce qui l'empêche encore de franchir le seuil. */
    public record Assessment(Hypothesis hypothesis, List<String> blockers) {
        public Assessment {
            blockers = List.copyOf(blockers);
        }
    }

    /**
     * Note un jeu d'hypothèses concurrentes. Deux passes : la réfutation d'abord, parce qu'une
     * hypothèse ne franchit le seuil que si une rivale a été écartée par une preuve.
     */
    public List<Assessment> assess(List<Hypothesis> hypotheses, List<ToolObservation> observations) {
        Map<String, ToolObservation> ledger = new HashMap<>();
        for (ToolObservation observation : observations) ledger.put(observation.evidenceId(), observation);

        Set<String> refuted = new LinkedHashSet<>();
        for (Hypothesis hypothesis : hypotheses) {
            if (!counted(hypothesis.refutingEvidence(), hypothesis.timeWindow(), ledger).isEmpty()) {
                refuted.add(hypothesis.hypothesisId());
            }
        }

        List<Assessment> result = new ArrayList<>();
        for (Hypothesis hypothesis : hypotheses) {
            result.add(refuted.contains(hypothesis.hypothesisId())
                    ? new Assessment(with(hypothesis, HypothesisStatus.REFUTED, 0.0), List.of("réfutée par une preuve"))
                    : score(hypothesis, ledger, refuted));
        }
        return result;
    }

    /** À l'épuisement du budget : ce qui n'est ni confirmé ni réfuté devient {@code INCONCLUSIVE}. */
    public static Hypothesis inconclusive(Hypothesis hypothesis) {
        return switch (hypothesis.status()) {
            case CONFIRMED, REFUTED, INCONCLUSIVE -> hypothesis;
            default -> with(hypothesis, HypothesisStatus.INCONCLUSIVE, hypothesis.confidenceScore());
        };
    }

    private Assessment score(Hypothesis hypothesis, Map<String, ToolObservation> ledger, Set<String> refuted) {
        List<ToolObservation> support = counted(hypothesis.supportingEvidence(), hypothesis.timeWindow(), ledger);
        Set<String> sources = new LinkedHashSet<>();
        support.forEach(observation -> sources.add(observation.source()));
        boolean rivalRefuted = refuted.stream().anyMatch(id -> !id.equals(hypothesis.hypothesisId()));

        double raw = PER_SOURCE * Math.min(2, sources.size())
                + PER_EXTRA * Math.min(2, Math.max(0, support.size() - Math.min(2, sources.size())))
                + (rivalRefuted && !support.isEmpty() ? RIVAL_REFUTED : 0.0);

        List<String> blockers = new ArrayList<>();
        if (sources.size() < 2) blockers.add("moins de deux sources distinctes à l'appui (" + sources.size() + ")");
        if (!rivalRefuted) blockers.add("aucune hypothèse concurrente réfutée par une preuve");
        hypothesis.missingChecks().stream().filter(HypothesisEngine::blocking)
                .forEach(check -> blockers.add("contrôle bloquant en attente : " + check));
        if (raw < threshold) blockers.add("score " + round(raw) + " sous le seuil " + threshold);

        // Sous le seuil d'au moins un dix-millième : un arrondi ne doit pas le faire franchir.
        double score = blockers.isEmpty() ? round(raw) : round(Math.min(raw, threshold - 0.0001));
        HypothesisStatus status = blockers.isEmpty() ? HypothesisStatus.CONFIRMED
                : support.isEmpty() ? HypothesisStatus.PROPOSED : HypothesisStatus.SUPPORTED;
        return new Assessment(with(hypothesis, status, score), blockers);
    }

    /** Les preuves citées qui renvoient à une observation comptable, dans la fenêtre, sans doublon. */
    private static List<ToolObservation> counted(List<Evidence> cited, String timeWindow, Map<String, ToolObservation> ledger) {
        Instant[] window = window(timeWindow);
        List<ToolObservation> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Evidence evidence : cited) {
            ToolObservation observation = evidence.evidenceId() == null ? null : ledger.get(evidence.evidenceId());
            if (observation == null || !observation.countable() || !seen.add(observation.evidenceId())) continue;
            if (!Objects.equals(normalise(observation.tool()), normalise(evidence.tool()))) continue;
            if (window != null && (window.length == 0 || observation.executedAt().isBefore(window[0])
                    || observation.executedAt().isAfter(window[1]))) continue;
            result.add(observation);
        }
        return result;
    }

    /** {@code null} sans fenêtre ; tableau vide quand elle est illisible, ce qui n'admet aucune preuve. */
    static Instant[] window(String timeWindow) {
        if (timeWindow == null || timeWindow.isBlank()) return null;
        String[] bounds = timeWindow.split("/", -1);
        if (bounds.length != 2) return new Instant[0];
        try {
            Instant start = Instant.parse(bounds[0].trim());
            Instant end = Instant.parse(bounds[1].trim());
            return end.isBefore(start) ? new Instant[0] : new Instant[] {start, end};
        }
        catch (DateTimeParseException ex) {
            return new Instant[0];
        }
    }

    static boolean blocking(String check) {
        return check != null && check.strip().toLowerCase(Locale.ROOT).startsWith(BLOCKING);
    }

    /** Spring AI retire les séparateurs des noms d'outils : on compare sans eux. */
    public static String normalise(String tool) {
        return tool == null ? "" : tool.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }

    private static Hypothesis with(Hypothesis h, HypothesisStatus status, Double score) {
        return new Hypothesis(h.hypothesisId(), h.statement(), status, score, h.timeWindow(), h.supportingEvidence(),
                h.refutingEvidence(), h.alternativeRuledOut(), h.missingChecks());
    }
}
