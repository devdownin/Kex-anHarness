// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Un outil, une mise en forme écrite dans le code. Le présentateur recopie les champs qu'il connaît
 * du résultat et n'en invente aucun : une valeur qu'il ne trouve pas devient « non mesurée » avec sa
 * raison, jamais un zéro.
 */
public interface SurfacePresenter {

    /** Le nom de l'outil, tel que le serveur MCP le déclare. */
    String tool();

    /**
     * @param result le résultat de l'outil, déjà lu comme JSON
     * @return la vue, ou vide si le résultat n'a pas la forme attendue
     */
    Optional<Presentation> present(JsonNode result, A2uiProperties limits);

    /** Les composants (liste plate, liée par identifiants) et le modèle de données qu'ils lisent. */
    record Presentation(List<Map<String, Object>> components, Map<String, Object> dataModel) {
        public Presentation {
            components = List.copyOf(components);
        }
    }
}
