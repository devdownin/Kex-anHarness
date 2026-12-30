// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Repère, dans un échange, l'appel d'outil répété à l'identique qui rend toujours la même chose : le
 * modèle tourne en rond, et seul le plafond d'appels l'arrêterait, une fois tout dépensé. Au troisième,
 * le modèle est prévenu ; à partir du cinquième, l'outil n'est plus appelé.
 *
 * <p>Un résultat qui change remet le compte à zéro : suivre l'avancement d'un travail reste permis.
 */
public final class RepeatedToolCalls {

    static final int WARN_AT = 3;
    static final int STOP_AFTER = 4;

    /** L'heure du relevé et l'identifiant tiré à chaque appel changent sans que la mesure change. */
    private static final Pattern VOLATILE = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d+)?)?(?:Z|[+-]\\d{2}:?\\d{2})?"
                    + "|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    private record Seen(String result, int times) { }

    private final Map<String, Seen> seen = new ConcurrentHashMap<>();

    /** Ce que le modèle lit à la place d'un appel de trop ; vide, et l'appel a lieu. */
    public Optional<String> refusal(String tool, String input) {
        Seen last = input == null ? null : seen.get(key(tool, input));
        return last == null || last.times() < STOP_AFTER ? Optional.empty()
                : Optional.of("[Appel non exécuté : " + tool + " a déjà rendu " + last.times()
                        + " fois le même résultat avec ces arguments. Répondez avec ce qui est établi, en disant ce qui manque.]");
    }

    /** Compte un appel réussi et rend, s'il se répète, l'avertissement à joindre à son résultat. */
    public Optional<String> completed(String tool, String input, String result) {
        if (input == null || result == null) return Optional.empty();
        String stable = VOLATILE.matcher(result).replaceAll("~");
        int times = seen.merge(key(tool, input), new Seen(stable, 1),
                (old, now) -> old.result().equals(now.result()) ? new Seen(stable, old.times() + 1) : now).times();
        return times < WARN_AT ? Optional.empty()
                : Optional.of("[Même appel, même résultat, " + times
                        + " fois. Changez d'outil ou d'arguments, ou répondez avec ce qui est établi.]");
    }

    private static String key(String tool, String input) {
        return tool + '\n' + input.strip();
    }
}
