// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.Map;

import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Action de compensation réversible (modèle STRATUS) déclarée par l'administrateur sur un
 * {@link ActionBinding}, déclenchable si {@link ActionVerification} conclut
 * {@link DecisionStatus#VERIFICATION_FAILED}.
 *
 * <p>{@code autoExecuteOnVerificationFailure} n'exécute automatiquement le retour arrière que pour
 * une action de risque {@link RiskLevel#N0} ou {@link RiskLevel#N1} ; à partir de {@code N2}, la
 * compensation est uniquement recommandée dans le compte rendu pour approbation humaine.
 */
public record RollbackBinding(String connection,
                              String tool,
                              @DefaultValue Map<String, Object> arguments,
                              @DefaultValue Map<String, String> argumentsFromAction,
                              @DefaultValue("false") boolean autoExecuteOnVerificationFailure) {

    @ConstructorBinding
    public RollbackBinding {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        argumentsFromAction = argumentsFromAction == null ? Map.of() : Map.copyOf(argumentsFromAction);
    }

    public RollbackBinding(String connection, String tool, Map<String, Object> arguments,
                           boolean autoExecuteOnVerificationFailure) {
        this(connection, tool, arguments, Map.of(), autoExecuteOnVerificationFailure);
    }
}
