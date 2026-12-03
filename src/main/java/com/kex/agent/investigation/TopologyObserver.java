// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.List;
import java.util.Map;

/**
 * Ce que le broker dit d'un topic, à la demande. Une lecture qui échoue n'est jamais un zéro : elle
 * laisse le champ absent et dit pourquoi dans {@code notObserved}.
 */
@FunctionalInterface
public interface TopologyObserver {

    /**
     * @param partitions {@code null} quand non observées
     * @param consumerGroups groupes vus sur le topic, avec leur verdict de lag quand il a été lu
     * @param notObserved ce qui n'a pas pu être lu, et pourquoi
     */
    record Observed(Integer partitions, Map<String, String> consumerGroups, List<String> notObserved) {
        public Observed {
            consumerGroups = consumerGroups == null ? Map.of() : Map.copyOf(consumerGroups);
            notObserved = notObserved == null ? List.of() : List.copyOf(notObserved);
        }

        public static Observed none(String reason) {
            return new Observed(null, Map.of(), List.of(reason));
        }
    }

    Observed observe(String topic);

    TopologyObserver DISABLED = topic -> Observed.none("observation désactivée (topology.observe=false)");
}
