// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

/**
 * Politique de gouvernance par capacité appliquée aux compétences A2A distantes (Phase P2).
 *
 * <p>Invariants non négociables : un agent non approuvé, révoqué ou {@code UNTRUSTED} est toujours
 * refusé ; une compétence déclarée mutante exige toujours une validation humaine explicite.
 */
public final class A2aCapabilityPolicy {

    public static final String CAPABILITY_DIAGNOSE = "A2A_DIAGNOSE";
    public static final String CAPABILITY_MUTATION = "A2A_MUTATION";

    public enum GovernanceAction {
        ALLOW_READ,
        REQUIRE_APPROVAL,
        DENY
    }

    public record Evaluation(GovernanceAction action, String capability, String reason) {
    }

    public Evaluation evaluate(A2aAgentRecord.A2aAgentView agent, String skillId, boolean mutating) {
        if (agent == null) {
            return new Evaluation(GovernanceAction.DENY, CAPABILITY_DIAGNOSE, "Agent A2A introuvable");
        }
        if (!agent.approved() || agent.trustLevel() == A2aAgentRecord.TrustLevel.UNTRUSTED) {
            return new Evaluation(GovernanceAction.DENY, CAPABILITY_DIAGNOSE,
                    "Agent A2A non approuvé : '" + agent.id() + "'");
        }
        if (!agent.enabled()) {
            return new Evaluation(GovernanceAction.DENY, CAPABILITY_DIAGNOSE,
                    "Agent A2A révoqué ou désactivé : '" + agent.id() + "'");
        }
        if (skillId != null && !skillId.isBlank()
                && agent.allowedSkills() != null && !agent.allowedSkills().isEmpty()
                && !agent.allowedSkills().contains(skillId.trim())) {
            return new Evaluation(GovernanceAction.DENY, CAPABILITY_DIAGNOSE,
                    "Compétence A2A hors liste autorisée : '" + skillId.trim() + "'");
        }
        if (mutating) {
            return new Evaluation(GovernanceAction.REQUIRE_APPROVAL, CAPABILITY_MUTATION,
                    "Toute compétence A2A mutante exige une validation humaine explicite");
        }
        return new Evaluation(GovernanceAction.ALLOW_READ, CAPABILITY_DIAGNOSE,
                "Lecture A2A autorisée pour l'agent approuvé '" + agent.id() + "'");
    }
}
