// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Ce que les serveurs MCP disent eux-mêmes de leurs outils, gardé pour ne servir qu'à restreindre.
 *
 * <p>Un outil n'est « lecture » que si une règle d'opérateur le dit ({@code kex.tools.rules}), et ce
 * statut ouvre trois portes : le cache des lectures, les réessais, l'emploi comme vérificateur. Un
 * serveur qui déclare ce même outil mutant ({@code readOnlyHint=false}, ou {@code destructiveHint=true}
 * sans {@code readOnlyHint=true}) contredit l'opérateur, et c'est le plus prudent des deux qui gagne :
 * une règle écrite avant que l'outil change de nature ferait sinon rejouer une écriture depuis le
 * cache au lieu de l'exécuter, ou la réessayer.
 *
 * <p>Seule une déclaration explicite compte. La spécification donne {@code readOnlyHint=false} par
 * défaut, mais beaucoup de serveurs n'envoient aucune annotation : lire ce défaut comme une
 * déclaration retirerait leur statut à tous les outils que l'opérateur a classés. Une annotation ne
 * rend jamais lecture un outil que l'opérateur n'a pas classé : un serveur ne s'accorde rien.
 */
@Component
public class DeclaredToolHints {

    private static final Logger log = LoggerFactory.getLogger(DeclaredToolHints.class);

    private final Set<String> mutating = ConcurrentHashMap.newKeySet();

    /** Retient la déclaration d'un outil nommé comme le voient les règles ({@code préfixe__outil}). */
    public void record(String tool, Map<String, Boolean> annotations) {
        if (tool == null) return;
        if (declaresMutation(annotations)) {
            if (mutating.add(tool)) log.warn("Le serveur MCP déclare {} mutant : il n'est ni mis en cache, ni réessayé, ni accepté comme vérificateur", tool);
        }
        else {
            mutating.remove(tool);
        }
    }

    public void record(String tool, Boolean readOnlyHint, Boolean destructiveHint) {
        Map<String, Boolean> annotations = new java.util.HashMap<>();
        if (readOnlyHint != null) annotations.put("readOnlyHint", readOnlyHint);
        if (destructiveHint != null) annotations.put("destructiveHint", destructiveHint);
        record(tool, annotations);
    }

    /** Vrai si le serveur a dit, explicitement, que cet outil peut écrire. */
    public boolean declaredMutating(String tool) {
        return tool != null && mutating.contains(tool);
    }

    static boolean declaresMutation(Map<String, Boolean> annotations) {
        if (annotations == null) return false;
        Boolean readOnly = annotations.get("readOnlyHint");
        Boolean destructive = annotations.get("destructiveHint");
        // destructiveHint ne vaut que pour un outil qui n'est pas en lecture (spécification MCP) :
        // readOnlyHint=true l'emporte, comme le ferait un client conforme.
        return Boolean.FALSE.equals(readOnly) || Boolean.TRUE.equals(destructive) && !Boolean.TRUE.equals(readOnly);
    }
}
