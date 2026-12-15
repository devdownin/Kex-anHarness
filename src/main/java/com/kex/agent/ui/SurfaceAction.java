// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.Map;

/**
 * Un bouton d'une vue et l'appel qu'il déclenche, gardé côté serveur.
 *
 * <p>Le navigateur ne renvoie que le nom de l'action et l'identifiant de la vue, jamais l'outil ni
 * ses arguments : ceux-ci viennent de l'appel d'origine ou du résultat de l'outil, et une page
 * modifiée ne peut pas les remplacer par d'autres.
 *
 * @param name      le nom de l'événement A2UI, de la liste blanche {@link #REFRESH}, {@link #RESUME}
 * @param label     le libellé du bouton
 * @param tool      l'outil MCP rappelé, en lecture seule — revérifié au moment du clic
 * @param arguments ses arguments
 */
public record SurfaceAction(String name, String label, String tool, Map<String, Object> arguments) {

    /** Relancer l'appel d'origine, avec ses arguments : la même question, à l'instant. */
    public static final String REFRESH = "refresh";

    /** Poursuivre un relevé interrompu là où il s'est arrêté, avec le jeton que l'outil a rendu. */
    public static final String RESUME = "resume";

    public SurfaceAction {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
    }
}
