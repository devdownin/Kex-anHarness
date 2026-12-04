// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.Map;

import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Simulation préalable d'une action : le même outil, appelé avec des arguments qui lui font décrire
 * ce qu'il ferait sans rien écrire ({@code dryRun: true} pour {@code kex_dlq_replay}). Elle part à la
 * création de la décision ; l'humain approuve ce qu'elle a rendu, et l'appel réel reçoit ce qu'elle a
 * produit — l'empreinte du plan, par exemple — pour que le serveur refuse si la plage a changé.
 *
 * <p>Une décision qui porte une simulation n'est jamais exécutée sans validation humaine : simuler
 * d'abord n'a de sens que si quelqu'un lit le résultat avant l'écriture.
 *
 * @param arguments  arguments qui l'emportent sur ceux de l'action pour la simulation. Obligatoires :
 *                   sans eux, la « simulation » serait l'appel réel.
 * @param carry      argument de l'appel réel → pointeur JSON dans la réponse de la simulation. Chaque
 *                   valeur doit être un scalaire, sinon la simulation est tenue pour échouée.
 * @param show       libellé → pointeur JSON, affiché à l'humain à côté des paramètres. Un pointeur qui
 *                   ne trouve rien s'affiche « absent », il n'empêche pas la validation.
 * @param decisionIdArgument argument de l'appel réel qui reçoit l'identifiant de la décision : la clé
 *                   d'idempotence d'un outil qui en demande une. Une seconde exécution de la même
 *                   décision porte la même clé, et ne republie rien.
 */
public record ActionSimulation(@DefaultValue Map<String, Object> arguments,
                               @DefaultValue Map<String, String> carry,
                               @DefaultValue Map<String, String> show,
                               String decisionIdArgument) {

    @ConstructorBinding
    public ActionSimulation {
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
        carry = carry == null ? Map.of() : Map.copyOf(carry);
        show = show == null ? Map.of() : Map.copyOf(show);
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("simulation.arguments est requis : sans argument qui la distingue, "
                    + "la simulation serait l'appel réel");
        }
        for (String pointer : carry.values()) requirePointer(pointer);
        for (String pointer : show.values()) requirePointer(pointer);
    }

    private static void requirePointer(String pointer) {
        if (pointer == null || !pointer.startsWith("/")) {
            throw new IllegalArgumentException("Un pointeur JSON explicite est requis : " + pointer);
        }
    }
}
