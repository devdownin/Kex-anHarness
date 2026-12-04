// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Trace d'une décision, identifiée pour l'audit et le support. {@code correlationId} relie la
 * décision au cycle, à l'anomalie et à l'entrée d'audit qui en découlent.
 *
 * @param estimatedImpact impact estimé de l'action, affiché avant toute validation humaine
 * @param actionArguments arguments proposés par le modèle pour l'outil lié, déjà filtrés sur la liste
 *                        autorisée de la liaison. Ils font partie de ce que l'humain valide : figés à la
 *                        création de la décision, ils ne changent plus jusqu'à l'exécution.
 * @param policyVersion   version de politique en vigueur au moment de la décision : sans elle, une
 *                        décision relue six mois plus tard est inexplicable
 * @param simulation      ce qu'a rendu la simulation préalable de l'action, quand la liaison en prévoit
 *                        une ({@link ActionSimulation}) ; {@code null} sinon. Figée comme les arguments :
 *                        c'est elle que l'humain approuve.
 * @param resolvedBy      qui l'a tranchée. Porté ici et pas seulement dans l'audit : distinguer une
 *                        exécution autonome d'une validation humaine est ce qui permet de mesurer
 *                        l'agent, et rapprocher deux historiques bornés séparément serait fragile.
 */
public record Decision(String id, String cycleId, String anomalyId, String processId, String processName,
                       Capability capability, String objective, String context, String action,
                       List<Observation> observations, String estimatedImpact, double confidence,
                       DecisionStatus status, String result, String policyVersion, String correlationId,
                       String resolvedBy, Instant decidedAt, Instant resolvedAt, Instant expiresAt,
                       Map<String, Object> actionArguments, Simulation simulation) {

    public Decision {
        actionArguments = actionArguments == null ? Map.of() : Map.copyOf(actionArguments);
    }

    public Decision(String id, String cycleId, String anomalyId, String processId, String processName,
                    Capability capability, String objective, String context, String action,
                    List<Observation> observations, String estimatedImpact, double confidence,
                    DecisionStatus status, String result, String policyVersion, String correlationId,
                    String resolvedBy, Instant decidedAt, Instant resolvedAt, Instant expiresAt,
                    Map<String, Object> actionArguments) {
        this(id, cycleId, anomalyId, processId, processName, capability, objective, context, action,
                observations, estimatedImpact, confidence, status, result, policyVersion, correlationId,
                resolvedBy, decidedAt, resolvedAt, expiresAt, actionArguments, null);
    }

    /** Décision sans arguments proposés : le cas de toute capacité qui n'en demande pas. */
    public Decision(String id, String cycleId, String anomalyId, String processId, String processName,
                    Capability capability, String objective, String context, String action,
                    List<Observation> observations, String estimatedImpact, double confidence,
                    DecisionStatus status, String result, String policyVersion, String correlationId,
                    String resolvedBy, Instant decidedAt, Instant resolvedAt, Instant expiresAt) {
        this(id, cycleId, anomalyId, processId, processName, capability, objective, context, action,
                observations, estimatedImpact, confidence, status, result, policyVersion, correlationId,
                resolvedBy, decidedAt, resolvedAt, expiresAt, Map.of());
    }


    /** Annote une décision sans la trancher : elle attend toujours, mais on sait pourquoi. */
    public Decision withResult(String note) {
        return new Decision(id, cycleId, anomalyId, processId, processName, capability, objective, context,
                action, observations, estimatedImpact, confidence, status, note, policyVersion,
                correlationId, resolvedBy, decidedAt, resolvedAt, expiresAt, actionArguments, simulation);
    }

    /** La même décision, avec la simulation que l'humain va lire. */
    public Decision withSimulation(Simulation outcome) {
        return new Decision(id, cycleId, anomalyId, processId, processName, capability, objective, context,
                action, observations, estimatedImpact, confidence, status, result, policyVersion,
                correlationId, resolvedBy, decidedAt, resolvedAt, expiresAt, actionArguments, outcome);
    }

    public Decision resolvedAs(DecisionStatus newStatus, String outcome, String actor, Instant at) {
        return new Decision(id, cycleId, anomalyId, processId, processName, capability, objective, context,
                action, observations, estimatedImpact, confidence, newStatus, outcome, policyVersion,
                correlationId, actor, decidedAt, at, expiresAt, actionArguments, simulation);
    }
}
