// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.DateTimeException;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/**
 * Ce que le métier attend d'un processus, déclaré par l'exploitant. Rien ici n'est mesuré : la
 * console l'affiche comme déclaré, à côté de ce que les outils ont mesuré, sans les confondre.
 *
 * @param criticality {@code null} quand rien n'est déclaré — pas « basse » par défaut
 * @param deadline    heure locale à laquelle le travail du jour doit être fait, au format {@code HH:mm}
 * @param zone        fuseau de l'échéance ; celui de la JVM quand il manque, qui n'est pas forcément
 *                    celui du métier — d'où la possibilité de le déclarer
 * @param impact      ce qu'une panne signifie pour le métier, en une phrase d'exploitant
 */
public record BusinessContext(Criticality criticality, String deadline, String zone, String impact) {

    static final int IMPACT_MAX = 200;

    public BusinessContext {
        deadline = blankToNull(deadline);
        zone = blankToNull(zone);
        impact = blankToNull(impact);
        if (deadline != null) {
            try {
                LocalTime.parse(deadline);
            } catch (DateTimeParseException ex) {
                throw new IllegalArgumentException("Échéance métier illisible (HH:mm attendu) : " + deadline, ex);
            }
        }
        if (zone != null) {
            try {
                ZoneId.of(zone);
            } catch (DateTimeException ex) {
                throw new IllegalArgumentException("Fuseau de l'échéance inconnu : " + zone, ex);
            }
        }
        if (impact != null && impact.length() > IMPACT_MAX) {
            throw new IllegalArgumentException("Impact métier trop long (" + IMPACT_MAX + " caractères au plus)");
        }
    }

    /** Fuseau effectif de l'échéance. */
    ZoneId zoneId() {
        return zone == null ? ZoneId.systemDefault() : ZoneId.of(zone);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
