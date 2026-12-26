// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Porte anti-régression à 5 invariants et classifieur déterministe de causes d'échec pour
 * {@link SelfImprovementMemory} (inspirés de Locira CRSI / {@code rsi.rs}).
 *
 * <p>Empêche d'accepter une modification du harnais qui :
 * <ol>
 *   <li>n'apporte pas un gain cible strictement supérieur au plancher ({@code minTargetGain}),</li>
 *   <li>ne corrige aucune des prédictions déclarées avant test (anti-coïncidence P8),</li>
 *   <li>détériore le jeu <em>held-out</em> au-delà de {@code maxHeldoutDrop},</li>
 *   <li>dépasse le budget de latence {@code p95},</li>
 *   <li>n'a pas été confirmée sur au moins {@code confirmPasses} passes indépendantes.</li>
 * </ol>
 */
public final class PromotionGate {

    /** Classe mutuellement exclusive séparant les défauts du harnais des plafonds du modèle. */
    public enum FailureClass {
        STALE_CONTRADICTION,
        INTERFACE_CONTRACT,
        COMPLETION_GATE,
        POLICY_CEILING,
        RETRIEVAL_MISS,
        CONTEXT_DILUTION,
        UNKNOWN
    }

    public record Config(
            double minTargetGain,
            double maxHeldoutDrop,
            double latencyBudgetMs,
            int confirmPasses,
            boolean requirePredictedFix) {

        public static final Config DEFAULT = new Config(0.01, 0.01, 2500.0, 2, true);

        public Config {
            if (!Double.isFinite(minTargetGain) || minTargetGain < 0.0) {
                throw new IllegalArgumentException("minTargetGain doit être >= 0");
            }
            if (!Double.isFinite(maxHeldoutDrop) || maxHeldoutDrop < 0.0) {
                throw new IllegalArgumentException("maxHeldoutDrop doit être >= 0");
            }
            if (!Double.isFinite(latencyBudgetMs) || latencyBudgetMs <= 0.0) {
                throw new IllegalArgumentException("latencyBudgetMs doit être > 0");
            }
            if (confirmPasses < 1) {
                throw new IllegalArgumentException("confirmPasses doit être >= 1");
            }
        }
    }

    public record Candidate(
            double baseTargetScore,
            double candidateTargetScore,
            Double baseHeldoutScore,
            Double candidateHeldoutScore,
            List<String> predictedFixes,
            List<String> actualFixed,
            double latencyP95Ms,
            int confirmedPasses,
            String surface) {

        public Candidate {
            predictedFixes = predictedFixes == null ? List.of() : List.copyOf(predictedFixes);
            actualFixed = actualFixed == null ? List.of() : List.copyOf(actualFixed);
            surface = surface == null ? "" : surface.strip();
        }
    }

    public record Decision(
            boolean accepted,
            String rejectReason,
            double targetDelta,
            Double heldoutDelta,
            List<String> realizedPredictedFixes) {

        public Decision {
            realizedPredictedFixes = realizedPredictedFixes == null ? List.of() : List.copyOf(realizedPredictedFixes);
        }
    }

    private PromotionGate() {}

    /** Classe une cause d'échec pour éviter le churn du harnais sur un plafond de modèle ({@code POLICY_CEILING}). */
    public static FailureClass classifyFailure(String rootCause, boolean recalledHit,
                                               int contextItemCount, boolean hasStaleConflict) {
        String low = rootCause == null ? "" : rootCause.toLowerCase(Locale.ROOT);
        if (hasStaleConflict || low.contains("outdated") || low.contains("périm") || low.contains("perim")
                || low.contains("superseded") || low.contains("contradict")) {
            return FailureClass.STALE_CONTRADICTION;
        }
        if (low.contains("schema") || low.contains("schéma") || low.contains("flag")
                || low.contains("header") || low.contains("json") || low.contains("truncat")
                || low.contains("tronqu") || low.contains("contract") || low.contains("format")) {
            return FailureClass.INTERFACE_CONTRACT;
        }
        if (low.contains("stopped early") || low.contains("prématur") || low.contains("unverified")
                || low.contains("non vérifi") || low.contains("completion") || low.contains("clôture")) {
            return FailureClass.COMPLETION_GATE;
        }
        if (low.contains("policy ceiling") || low.contains("plafond modèle") || low.contains("pareto")
                || low.contains("theorem") || low.contains("convergence bound") || low.contains("capacité modèle")) {
            return FailureClass.POLICY_CEILING;
        }
        if (!recalledHit || low.contains("not recalled") || low.contains("non rappel") || low.contains("missing memory")) {
            return FailureClass.RETRIEVAL_MISS;
        }
        if (contextItemCount >= 5 || low.contains("dilut") || low.contains("distract") || low.contains("bruit")) {
            return FailureClass.CONTEXT_DILUTION;
        }
        return FailureClass.UNKNOWN;
    }

    /** Évalue les 5 invariants anti-régression sur une évolution candidate du harnais. */
    public static Decision evaluate(Candidate candidate, Config config) {
        Objects.requireNonNull(candidate, "candidate requis");
        Config cfg = config == null ? Config.DEFAULT : config;
        double targetDelta = candidate.candidateTargetScore() - candidate.baseTargetScore();
        Double heldoutDelta = (candidate.baseHeldoutScore() != null && candidate.candidateHeldoutScore() != null)
                ? candidate.candidateHeldoutScore() - candidate.baseHeldoutScore()
                : null;

        Set<String> predicted = new LinkedHashSet<>();
        for (String item : candidate.predictedFixes()) {
            if (item != null && !item.isBlank()) {
                predicted.add(item.strip().toLowerCase(Locale.ROOT));
            }
        }
        List<String> realized = candidate.actualFixed().stream()
                .filter(Objects::nonNull)
                .filter(item -> predicted.contains(item.strip().toLowerCase(Locale.ROOT)))
                .toList();

        // Invariant 1 : amélioration stricte sur la cible.
        if (targetDelta <= cfg.minTargetGain() - 1e-9) {
            return new Decision(false,
                    String.format(Locale.ROOT, "gain cible %.4f <= minTargetGain %.4f", targetDelta, cfg.minTargetGain()),
                    targetDelta, heldoutDelta, realized);
        }

        // Invariant 2 : au moins une prédiction déclarée réalisée (anti-coïncidence P8).
        if (cfg.requirePredictedFix() && !"weights".equalsIgnoreCase(candidate.surface())
                && !predicted.isEmpty() && realized.isEmpty()) {
            return new Decision(false,
                    "aucune prédiction déclarée n'a été réalisée (zero-fix prediction mismatch)",
                    targetDelta, heldoutDelta, realized);
        }

        // Invariant 3 : non-régression sur le jeu held-out.
        if (heldoutDelta != null && heldoutDelta < -cfg.maxHeldoutDrop() - 1e-9) {
            return new Decision(false,
                    String.format(Locale.ROOT, "régression held-out %.4f > maxHeldoutDrop %.4f",
                            -heldoutDelta, cfg.maxHeldoutDrop()),
                    targetDelta, heldoutDelta, realized);
        }

        // Invariant 4 : respect du budget de latence p95.
        if (candidate.latencyP95Ms() > cfg.latencyBudgetMs()) {
            return new Decision(false,
                    String.format(Locale.ROOT, "latence p95 %.2fms > budget %.2fms",
                            candidate.latencyP95Ms(), cfg.latencyBudgetMs()),
                    targetDelta, heldoutDelta, realized);
        }

        // Invariant 5 : confirmation multi-passes / multi-graines.
        if (candidate.confirmedPasses() < cfg.confirmPasses()) {
            return new Decision(false,
                    "passes confirmées " + candidate.confirmedPasses() + " < confirmPasses " + cfg.confirmPasses(),
                    targetDelta, heldoutDelta, realized);
        }

        return new Decision(true, null, targetDelta, heldoutDelta, realized);
    }
}
