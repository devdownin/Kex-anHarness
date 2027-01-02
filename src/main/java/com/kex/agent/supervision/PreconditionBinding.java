// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.Map;

import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Précondition déterministe déclarée par l'administrateur et vérifiée en lecture seule juste avant
 * l'exécution d'une action (ex. pour Kafka : {@code /replicas < /partitionCount} avant scale-up,
 * ou {@code /clusterHealth == "HEALTHY"} avant redémarrage d'un consommateur).
 */
public record PreconditionBinding(String connection,
                                  String tool,
                                  @DefaultValue Map<String, Object> arguments,
                                  String resultPointer,
                                  @DefaultValue("EQ") Operator operator,
                                  Object expectedValue,
                                  String comparePointer,
                                  String measuredPointer,
                                  String description) {

    public enum Operator { EQ, LT, LTE, GT, GTE }

    @ConstructorBinding
    public PreconditionBinding {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        operator = operator == null ? Operator.EQ : operator;
    }

    public PreconditionBinding(String connection, String tool, Map<String, Object> arguments,
                               String resultPointer, Operator operator, Object expectedValue,
                               String comparePointer, String measuredPointer) {
        this(connection, tool, arguments, resultPointer, operator, expectedValue, comparePointer, measuredPointer, null);
    }
}
