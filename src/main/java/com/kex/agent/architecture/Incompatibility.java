// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.util.List;

/**
 * Un écart entre ce que les manifestes en vigueur déclarent les uns des autres. Il ne parle que des
 * composants déclarés : un producteur hors d'ARGOS n'y figure pas, d'où « aucun composant déclaré »
 * plutôt que « personne » dans chaque message.
 *
 * @param subject    le topic logique, ou {@code processus#ordre} pour un lien de flux
 * @param components les composants touchés, triés
 */
public record Incompatibility(Kind kind, Severity severity, String subject, List<String> components,
                              String message) {

    public enum Kind {
        /** Un topic consommé qu'aucun composant déclaré ne produit : le critère de l'action A2.2. */
        CONSUMER_WITHOUT_PRODUCER,
        /** Le type d'événement attendu par un consommateur n'est produit par aucun producteur du topic. */
        EVENT_TYPE_NOT_PRODUCED,
        /** Deux composants consomment un topic sous le même groupe : ils se partageraient les messages. */
        SHARED_CONSUMER_GROUP,
        /** Deux étapes différentes d'un même processus déclarent le même rang. */
        FLOW_STEP_CONFLICT,
        /** Un topic produit que personne parmi les déclarés ne consomme : souvent légitime (consommateur externe). */
        PRODUCER_WITHOUT_CONSUMER
    }

    public enum Severity {
        WARNING,
        INFO
    }
}
