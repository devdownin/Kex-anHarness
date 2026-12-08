// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.util.Optional;

/**
 * Met en forme le résultat d'un outil en une vue A2UI, à partir de ce que l'outil a rendu et de rien
 * d'autre. Le modèle n'y prend aucune part : un tableau de retard qu'il aurait rempli se lirait comme
 * une mesure sans en être une, ce que {@link AnswerEvidence} signale déjà pour le texte.
 *
 * <p>Déclarée ici plutôt que dans le paquet {@code ui} : l'enregistreur d'outils l'appelle sans
 * dépendre de la façon dont les vues sont construites, et une installation qui n'active pas A2UI
 * n'en a simplement aucune.
 */
@FunctionalInterface
public interface SurfaceComposer {

    /**
     * @param tool   le nom de l'outil tel que le modèle l'a appelé
     * @param result son résultat, tel que rendu au modèle ; {@code null} si l'appel a échoué
     * @return la vue, ou vide quand aucun présentateur ne connaît l'outil ou que le résultat n'a pas
     *         la forme attendue — jamais une vue devinée
     */
    Optional<AgentEvent.Surface> compose(String tool, String result);
}
