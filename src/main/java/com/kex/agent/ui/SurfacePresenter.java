// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Un outil, une mise en forme écrite dans le code. Le présentateur recopie les champs qu'il connaît
 * du résultat et n'en invente aucun : une valeur qu'il ne trouve pas devient « non mesurée » avec sa
 * raison, jamais un zéro.
 */
public interface SurfacePresenter {

    /** Le nom de l'outil, tel que le serveur MCP le déclare. */
    String tool();

    /** Les outils dont ce présentateur met le résultat en forme : le sien, par défaut. */
    default Set<String> tools() {
        return Set.of(tool());
    }

    /**
     * @param result le résultat de l'outil, déjà lu comme JSON
     * @return la vue, ou vide si le résultat n'a pas la forme attendue
     */
    Optional<Presentation> present(JsonNode result, A2uiProperties limits);

    /**
     * Les actions que la vue propose, toutes en lecture seule. Aucune par défaut : un bouton
     * s'ajoute outil par outil, quand on sait ce qu'il relance.
     *
     * @param tool      l'outil appelé, parmi {@link #tools()}
     * @param result    le résultat de l'outil
     * @param arguments les arguments de l'appel d'origine ; {@code null} quand on ne les connaît pas,
     *                  et alors aucun rafraîchissement n'est possible
     */
    default List<SurfaceAction> actions(String tool, JsonNode result, Map<String, Object> arguments) {
        return List.of();
    }

    /** Les composants (liste plate, liée par identifiants) et le modèle de données qu'ils lisent. */
    record Presentation(List<Map<String, Object>> components, Map<String, Object> dataModel) {
        public Presentation {
            components = List.copyOf(components);
        }
    }
}
