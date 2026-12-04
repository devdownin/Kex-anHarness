// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Ce qu'une simulation a rendu, figé dans la décision : c'est ce que l'humain approuve.
 *
 * @param arguments ce qui a été envoyé à la simulation, arguments fixes de l'action compris : la cible
 *                  exacte, lisible clé → valeur, et non un libellé écrit par le modèle
 * @param carried   valeurs recopiées dans l'appel réel (l'empreinte du plan)
 * @param shown     valeurs affichées avant validation (nombre d'enregistrements, plage)
 */
public record Simulation(Instant at, Map<String, Object> arguments, Map<String, Object> carried,
                         Map<String, Object> shown) {

    public Simulation {
        // LinkedHashMap plutôt que Map.copyOf : l'ordre de la configuration est l'ordre d'affichage.
        arguments = arguments == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
        carried = carried == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(carried));
        shown = shown == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(shown));
    }
}
