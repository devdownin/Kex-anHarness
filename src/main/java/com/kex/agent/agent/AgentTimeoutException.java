// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.time.Duration;

public class AgentTimeoutException extends RuntimeException {

    private final String conversationId;
    private final boolean duringTool;

    public AgentTimeoutException(Duration timeout, String conversationId) {
        this(timeout, conversationId, false);
    }

    public AgentTimeoutException(Duration timeout, String conversationId, boolean duringTool) {
        super("Pas de réponse complète en %ds".formatted(timeout.toSeconds()));
        this.conversationId = conversationId;
        this.duringTool = duringTool;
    }

    /**
     * Le plafond est tombé pendant qu'un outil tournait : c'est l'outil qui a pris le temps, pas
     * le modèle. Le disjoncteur du modèle ne doit pas le compter (voir {@code ModelFailures}).
     */
    public boolean duringTool() {
        return duringTool;
    }

    /**
     * L'échange continue en arrière-plan : l'appel bloquant de Spring AI n'est pas interruptible,
     * et sa réponse sera écrite dans cette conversation après que l'appelant a reçu son échec. Sans
     * cet identifiant, celui qui n'en avait pas fourni ne saurait même pas où elle atterrit.
     */
    public String conversationId() {
        return conversationId;
    }
}
