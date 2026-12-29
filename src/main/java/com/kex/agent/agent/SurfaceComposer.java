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
     * @return la vue, ou vide quand aucun présentateur ne connaît l'outil ou que le résultat n'a pas
     *         la forme attendue — jamais une vue devinée
     */
    Optional<AgentEvent.Surface> compose(ToolOutcome outcome);

    /** Un résultat seul : la vue n'aura aucune action, faute de savoir qui l'a demandée et comment. */
    default Optional<AgentEvent.Surface> compose(String tool, String result) {
        return compose(new ToolOutcome(tool, null, result, null));
    }

    /**
     * Un appel d'outil terminé.
     *
     * @param tool   le nom de l'outil tel que le modèle l'a appelé
     * @param input  ses arguments, en JSON ; {@code null} quand l'appelant ne les a pas transmis
     * @param result son résultat complet, contrôlé et masqué ; le modèle, lui, peut n'en recevoir qu'un extrait
     * @param owner  l'espace de l'appelant ({@code kex.owner}) : seul lui pourra déclencher les
     *               actions de la vue ; {@code null} et la vue n'en a aucune
     */
    record ToolOutcome(String tool, String input, String result, String owner) { }
}
