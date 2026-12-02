// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.net.URI;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * Frontière interne stable du client A2A v1.0.1 : masque le transport JSON-RPC/HTTP au reste du
 * Harness.
 */
public interface A2aClient {

    /** Récupère et valide {@code /.well-known/agent-card.json} depuis l'endpoint de base. */
    A2aAgentCard fetchAgentCard(URI baseEndpoint, String bearerToken);

    /** Soumet un message ({@code message/send}) à un agent approuvé, sous contrôle anti-boucle. */
    A2aTask sendMessage(A2aAgentRecord agent, String message, String contextId, A2aDelegationContext delegation);

    /**
     * Même envoi, avec un délai propre à l'appel : un {@code SendMessage} bloquant attend la fin de
     * la tâche distante, et un agent qui consulte un modèle dépasse volontiers les 30 s de
     * {@code request-timeout}. La délégation fixe ce délai d'après sa propre échéance.
     */
    default A2aTask sendMessage(A2aAgentRecord agent, String message, String contextId,
                                A2aDelegationContext delegation, Duration timeout) {
        return sendMessage(agent, message, contextId, delegation);
    }

    /**
     * Soumet un message en flux SSE ({@code message/stream}) et notifie {@code listener} au fil des
     * événements. Retombe proprement sur {@link #sendMessage} si le pair ne supporte pas le flux.
     */
    default A2aTask streamMessage(A2aAgentRecord agent, String message, String contextId,
                                  A2aDelegationContext delegation, Consumer<A2aStreamEvent> listener) {
        A2aTask task = sendMessage(agent, message, contextId, delegation);
        if (listener != null) {
            listener.accept(new A2aStreamEvent(task.id(), task.state(), task.statusMessage(),
                    true, task.observedAt(), task.remoteAgentId()));
        }
        return task;
    }

    /** Lit l'état et les artefacts courants d'une tâche distante ({@code tasks/get}). */
    A2aTask getTask(A2aAgentRecord agent, String taskId);

    /** Demande l'annulation d'une tâche distante ({@code tasks/cancel}). */
    A2aTask cancelTask(A2aAgentRecord agent, String taskId);
}
