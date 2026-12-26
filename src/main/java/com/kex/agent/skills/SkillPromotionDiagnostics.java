// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.skills;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.kex.agent.harness.PromotionGate;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.ProbeContract;
import com.kex.agent.memory.SkillProbe;

/**
 * Diagnostic consultatif pré-approbation d'une compétence {@code PENDING} : combine le dernier
 * rejeu contrastif {@link SkillProbe}, son éventuel contrat déterministe {@link ProbeContract},
 * la porte anti-régression {@link PromotionGate} à 5 invariants et les précédents déjà rejetés.
 *
 * <p>Ne tranche jamais à la place de l'administrateur et n'invente aucune note de qualité :
 * chaque signal vient d'un rejeu mesuré ou d'une clause déterministe.
 */
public final class SkillPromotionDiagnostics {

    public static final String ADVISORY_NOTE =
            "Diagnostic consultatif uniquement : seul un administrateur humain tranche l'approbation ou le rejet.";

    public record PromotionCheck(
            String skillId,
            String title,
            int probeCount,
            int rejectedPrecedentCount,
            SkillProbe.Outcome latestOutcome,
            ProbeContract.RunSummary latestContract,
            PromotionGate.FailureClass failureClass,
            PromotionGate.Decision decision,
            boolean advisoryOnly,
            String note) {}

    private SkillPromotionDiagnostics() {}

    /** Produit le diagnostic pré-approbation d'une compétence en attente. */
    public static PromotionCheck evaluate(LearningEntry pending, List<LearningEntry> precedents) {
        Objects.requireNonNull(pending, "pending requis");
        List<LearningEntry> safePrecedents = precedents == null ? List.of() : precedents;
        List<SkillProbe> probes = pending.probes();
        if (probes.isEmpty()) {
            PromotionGate.Decision decision = new PromotionGate.Decision(false,
                    "aucun rejeu contrastif attaché à cette compétence", 0.0, null, List.of());
            return new PromotionCheck(pending.id(), pending.title(), 0, safePrecedents.size(),
                    null, null, PromotionGate.FailureClass.UNKNOWN, decision, true, ADVISORY_NOTE);
        }

        SkillProbe latest = probes.getLast();
        SkillProbe.Outcome outcome = latest.reading() == null ? null : latest.reading().outcome();
        ProbeContract.RunSummary contract = latest.contractResult();

        double baseScore;
        double candidateScore;
        if (contract != null && contract.referenceTotal() > 0 && contract.candidateTotal() > 0) {
            baseScore = (double) contract.referencesPassed() / contract.referenceTotal();
            candidateScore = (double) contract.candidatesPassed() / contract.candidateTotal();
        }
        else {
            baseScore = successRate(latest.references());
            candidateScore = successRate(latest.candidates());
        }

        List<String> predicted = latest.provenance() == null ? List.of() : latest.provenance().predictedEffects();
        List<String> observed = new ArrayList<>(latest.toolsAdded());
        if (contract != null && contract.stableImprovement()) {
            observed.add(contract.contract());
            // Si des effets prédits sont fournis et qu'un contrat déterministe prouve une amélioration
            // stable sur 100 % des passes, relier les effets prédits citant un outil ajouté.
        }

        int confirmedPasses = 0;
        if (outcome == SkillProbe.Outcome.STABLE_DIFFERENCE || (contract != null && contract.stableImprovement())) {
            confirmedPasses = Math.min(latest.references().size(), latest.candidates().size());
        }

        // Quand un contrat est absent mais qu'une différence stable d'outils est mesurée sans erreur,
        // on laisse targetDelta refléter le taux de succès mesuré (zéro gain inventé).
        PromotionGate.Candidate candidate = new PromotionGate.Candidate(
                baseScore, candidateScore, null, null, predicted, observed, 0.0, confirmedPasses, "skill");
        PromotionGate.Decision decision = PromotionGate.evaluate(candidate, PromotionGate.Config.DEFAULT);

        String rootCause = latest.provenance() == null ? null : latest.provenance().rootCause();
        boolean recalledHit = latest.candidates().stream()
                .anyMatch(run -> run.skillsRead().contains(pending.id()))
                || latest.evicted().isEmpty();
        int contextItems = latest.companions().size() + latest.displaced().size() + latest.evicted().size();
        boolean hasStaleConflict = !safePrecedents.isEmpty();
        PromotionGate.FailureClass failureClass = PromotionGate.classifyFailure(
                rootCause, recalledHit, contextItems, hasStaleConflict);

        return new PromotionCheck(pending.id(), pending.title(), probes.size(), safePrecedents.size(),
                outcome, contract, failureClass, decision, true, ADVISORY_NOTE);
    }

    private static double successRate(List<SkillProbe.Run> runs) {
        if (runs == null || runs.isEmpty()) return 0.0;
        long ok = runs.stream().filter(run -> run.error() == null && run.failedCalls() == 0).count();
        return (double) ok / runs.size();
    }
}
