// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import com.kex.agent.config.RoutingDecision;

/**
 * Le modèle a répondu, mais pas au format demandé. La réponse a coûté : {@link #usage()} et
 * {@link #finishReason()} suivent l'erreur, sinon l'appelant ne peut ni la compter, ni distinguer un
 * JSON coupé au plafond de sortie d'un JSON simplement faux.
 */
public class StructuredOutputException extends RuntimeException {

    private transient AgentUsage usage;
    private transient RoutingDecision routing;
    private String finishReason;

    public StructuredOutputException(Throwable cause) {
        super("Le modèle n'a pas rendu un JSON conforme au schéma demandé", cause);
    }

    public StructuredOutputException(String detail) {
        super("Le modèle n'a pas rendu un JSON conforme au schéma demandé : " + detail);
    }

    StructuredOutputException measured(AgentUsage usage, String finishReason, RoutingDecision routing) {
        this.usage = usage;
        this.finishReason = finishReason;
        this.routing = routing;
        return this;
    }

    /** {@code null} quand le fournisseur ne l'a pas dit. */
    public AgentUsage usage() {
        return usage;
    }

    public String finishReason() {
        return finishReason;
    }

    public RoutingDecision routing() {
        return routing;
    }
}
