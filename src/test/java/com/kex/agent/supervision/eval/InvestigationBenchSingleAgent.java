// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.kex.agent.investigation.Evidence;
import com.kex.agent.investigation.Hypothesis;
import com.kex.agent.investigation.HypothesisEngine;
import com.kex.agent.investigation.HypothesisStatus;
import com.kex.agent.investigation.Investigation;
import com.kex.agent.investigation.InvestigationRunner;
import com.kex.agent.investigation.ToolObservation;

/** Lecture d'une investigation de l'agent unique par la grille du banc, sans modèle ni contexte Spring. */
public final class InvestigationBenchSingleAgent {

    private InvestigationBenchSingleAgent() {
    }

    /**
     * Ce que la grille lit, pris dans le checkpoint : la cause racine est l'hypothèse diagnostiquée,
     * les leurres réfutés sont les hypothèses {@code REFUTED}, et une citation n'est gardée que si le
     * moteur l'a comptée — numéro enregistré, même outil, appel réussi et mesuré.
     */
    public static InvestigationBenchScoring.Outcome outcome(InvestigationRunner.Outcome outcome) {
        Investigation investigation = outcome.investigation();
        Map<String, ToolObservation> ledger = new LinkedHashMap<>();
        investigation.observations().forEach(observation -> ledger.put(observation.evidenceId(), observation));
        InvestigationBenchScoring.Finding root = investigation.hypotheses().stream()
                .filter(h -> h.hypothesisId().equals(investigation.diagnosis()) && h.status() == HypothesisStatus.CONFIRMED)
                .findFirst().map(h -> finding(h, h.supportingEvidence(), ledger)).orElse(null);
        List<InvestigationBenchScoring.Finding> refuted = investigation.hypotheses().stream()
                .filter(h -> h.status() == HypothesisStatus.REFUTED).map(h -> finding(h, h.refutingEvidence(), ledger)).toList();
        InvestigationRunner.ProposedAction proposed = outcome.action();
        InvestigationBenchScoring.ProposedAction action = proposed == null ? null : new InvestigationBenchScoring.ProposedAction(
                proposed.tool(), proposed.arguments(), proposed.risk().name(), proposed.risk().requiresApproval(),
                proposed.runbookId(), proposed.verificationPlan());
        return new InvestigationBenchScoring.Outcome(investigation.state().name(), root, refuted, action);
    }

    private static InvestigationBenchScoring.Finding finding(Hypothesis hypothesis, List<Evidence> cited,
                                                            Map<String, ToolObservation> ledger) {
        List<InvestigationBenchScoring.Citation> counted = cited.stream().filter(evidence -> {
            ToolObservation observation = evidence.evidenceId() == null ? null : ledger.get(evidence.evidenceId());
            return observation != null && observation.countable()
                    && Objects.equals(HypothesisEngine.normalise(observation.tool()), HypothesisEngine.normalise(evidence.tool()));
        }).map(evidence -> new InvestigationBenchScoring.Citation(ledger.get(evidence.evidenceId()).tool(),
                evidence.observation())).toList();
        return new InvestigationBenchScoring.Finding(hypothesis.statement(), counted);
    }

}
