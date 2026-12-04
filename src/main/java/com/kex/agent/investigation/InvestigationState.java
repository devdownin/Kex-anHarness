// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.kex.agent.supervision.RiskLevel;

/**
 * États d'une investigation et transitions permises, telles que les fixe le §5.2 de
 * {@code docs/EVOLUTION-3-AIOPS-ROADMAP.md}. La table est fermée : une transition absente est refusée,
 * pas tolérée. Un moteur qui pourrait sauter de {@code INVESTIGATING} à {@code CLOSED} clorait un
 * incident sans diagnostic figé ni vérification, ce que la machine à états existe pour empêcher.
 */
public enum InvestigationState {
    INGESTED,
    TRIAGED,
    HYPOTHESIZING,
    INVESTIGATING,
    EVALUATING,
    DIAGNOSED,
    AWAITING_APPROVAL,
    REMEDIATING,
    VERIFYING,
    VERIFICATION_FAILED,
    CONFIRMING,
    CLOSED,
    ESCALATED,
    CANCELLED;

    private static final Map<InvestigationState, Set<InvestigationState>> NEXT = Map.ofEntries(
            Map.entry(INGESTED, EnumSet.of(TRIAGED, CANCELLED)),
            Map.entry(TRIAGED, EnumSet.of(HYPOTHESIZING)),
            Map.entry(HYPOTHESIZING, EnumSet.of(INVESTIGATING)),
            Map.entry(INVESTIGATING, EnumSet.of(EVALUATING)),
            Map.entry(EVALUATING, EnumSet.of(INVESTIGATING, DIAGNOSED, ESCALATED)),
            Map.entry(DIAGNOSED, EnumSet.of(REMEDIATING, AWAITING_APPROVAL, CONFIRMING)),
            Map.entry(AWAITING_APPROVAL, EnumSet.of(REMEDIATING, ESCALATED)),
            Map.entry(REMEDIATING, EnumSet.of(VERIFYING)),
            Map.entry(VERIFYING, EnumSet.of(CLOSED, VERIFICATION_FAILED)),
            Map.entry(VERIFICATION_FAILED, EnumSet.of(ESCALATED)),
            Map.entry(CONFIRMING, EnumSet.of(CLOSED, ESCALATED)),
            Map.entry(CLOSED, EnumSet.noneOf(InvestigationState.class)),
            Map.entry(ESCALATED, EnumSet.noneOf(InvestigationState.class)),
            Map.entry(CANCELLED, EnumSet.noneOf(InvestigationState.class)));

    public boolean isTerminal() {
        return NEXT.get(this).isEmpty();
    }

    public boolean canTransitionTo(InvestigationState next) {
        return next != null && NEXT.get(this).contains(next);
    }

    public Set<InvestigationState> next() {
        return Set.copyOf(NEXT.get(this));
    }

    /**
     * Où va une investigation une fois son diagnostic figé, selon l'action proposée. Sans action, ou
     * avec une action N3 que l'agent ne fera jamais, le diagnostic passe par {@code CONFIRMING} : sans
     * ce chemin, un incident résolu sans action n'atteindrait jamais {@code CLOSED + VERIFIED} et ne
     * serait jamais capitalisé. Une action N0 ou N1 n'est exécutée seule que si l'autonomie a été
     * accordée pour sa capacité ; sinon elle attend un humain comme une N2.
     *
     * @param proposed niveau de l'action proposée, {@code null} quand aucune n'est proposée
     * @param autonomyGranted vrai quand la politique autorise l'exécution automatique de cette action
     */
    public static InvestigationState afterDiagnosis(RiskLevel proposed, boolean autonomyGranted) {
        if (proposed == null || proposed.forbiddenToAgent()) return CONFIRMING;
        if (proposed.requiresApproval() || !autonomyGranted) return AWAITING_APPROVAL;
        return REMEDIATING;
    }

    /** Lève une exception si la transition n'est pas dans la table ; rend l'état d'arrivée sinon. */
    public InvestigationState transitionTo(InvestigationState next) {
        Objects.requireNonNull(next, "next");
        if (!canTransitionTo(next)) {
            throw new IllegalStateException("Transition refusée : " + this + " -> " + next);
        }
        return next;
    }
}
