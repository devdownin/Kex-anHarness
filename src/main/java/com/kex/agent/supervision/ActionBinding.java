// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Outil MCP lié à une capacité. Sans liaison, la capacité reste recommandable mais inexécutable —
 * et c'est l'état par défaut : un agent n'hérite pas du droit d'agir d'une installation.
 *
 * @param arguments arguments fixes ; {@code processId} et {@code decisionId} y sont ajoutés à
 *                  l'appel pour que l'outil sache sur quoi il agit
 * @param allowedArguments noms des arguments que le modèle peut proposer pour cette action. Vide par
 *                  défaut : rien de ce que le modèle écrit n'atteint l'outil. Un argument fixe ou
 *                  {@code processId}/{@code decisionId} l'emporte toujours sur une proposition. Une
 *                  décision qui en porte n'est jamais exécutée sans validation humaine.
 * @param risk niveau de l'action sur l'échelle N0–N3, déclaré par l'exploitant ; {@code null} quand il
 *                  ne l'a pas déclaré — la console dit alors « non déclaré », sans en deviner un. Il ne
 *                  fait que restreindre : N2 n'est jamais exécutée par l'agent seul, N3 jamais par lui.
 * @param simulation appel préalable du même outil qui décrit l'action sans l'exécuter ; {@code null}
 *                  quand l'outil n'en offre pas. Voir {@link ActionSimulation}.
 * @param preconditions vérifications lecture seule évaluées juste avant l'action (fail-closed)
 * @param rollback action de compensation réversible en cas de {@code VERIFICATION_FAILED}
 * @param cooldown délai minimal entre deux exécutions sur un même processus ({@code 0s} = aucun)
 * @param maxPerHour plafond horaire d'exécutions par couple {@code (processId, capability)} ({@code 0} = illimité)
 */
public record ActionBinding(String connection, String tool, @DefaultValue Map<String, Object> arguments,
                            VerificationBinding verification, @DefaultValue List<String> allowedArguments,
                            RiskLevel risk, ActionSimulation simulation,
                            @DefaultValue List<PreconditionBinding> preconditions,
                            RollbackBinding rollback,
                            @DefaultValue("0s") Duration cooldown,
                            @DefaultValue("0") int maxPerHour) {

    @ConstructorBinding
    public ActionBinding {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        allowedArguments = allowedArguments == null ? List.of() : List.copyOf(allowedArguments);
        preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
        cooldown = cooldown == null ? Duration.ZERO : cooldown;
        if (cooldown.isNegative()) {
            throw new IllegalArgumentException("action.cooldown ne peut pas être négatif");
        }
        if (maxPerHour < 0) {
            throw new IllegalArgumentException("action.maxPerHour ne peut pas être négatif");
        }
    }

    public ActionBinding(String connection, String tool, Map<String, Object> arguments,
                         VerificationBinding verification, List<String> allowedArguments,
                         RiskLevel risk, ActionSimulation simulation) {
        this(connection, tool, arguments, verification, allowedArguments, risk, simulation,
                List.of(), null, Duration.ZERO, 0);
    }

    public ActionBinding(String connection, String tool, Map<String, Object> arguments,
                         VerificationBinding verification, List<String> allowedArguments, RiskLevel risk) {
        this(connection, tool, arguments, verification, allowedArguments, risk, null);
    }

    public ActionBinding(String connection, String tool, Map<String, Object> arguments,
                         VerificationBinding verification, List<String> allowedArguments) {
        this(connection, tool, arguments, verification, allowedArguments, null);
    }

    public ActionBinding(String connection, String tool, Map<String, Object> arguments,
                         VerificationBinding verification) {
        this(connection, tool, arguments, verification, List.of());
    }

    /** Existing configurations and callers remain executable, explicitly without outcome proof. */
    public ActionBinding(String connection, String tool, Map<String, Object> arguments) {
        this(connection, tool, arguments, null);
    }
}
