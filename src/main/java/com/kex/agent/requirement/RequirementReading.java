// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.time.Instant;

/**
 * Le dernier verdict d'une exigence : la valeur lue, le seuil approuvé, et la requête qui permet de le
 * refaire à la main.
 *
 * @param value     dans l'unité de l'ENF ; {@code null} quand rien n'a été mesuré, jamais zéro
 * @param reason    pourquoi ce n'est pas un verdict ({@code INCONCLUSIVE}, {@code UNKNOWN},
 *                  {@code UNSUPPORTED}) ; {@code null} sinon
 * @param investigation l'investigation que ce dépassement a ouverte ou rejointe ; {@code null} sinon
 * @param since     depuis quand l'exigence est dans cet état, aux contrôles de cette instance
 */
public record RequirementReading(String componentId, String commit, String nfrId, String metric, String aggregation,
                                 String window, String unit, String comparator, Double threshold, String criticality,
                                 Status status, Double value, String reason, String query, Instant since,
                                 Instant checkedAt, String investigation) {

    RequirementReading withInvestigation(String id) {
        return new RequirementReading(componentId, commit, nfrId, metric, aggregation, window, unit, comparator, threshold,
                criticality, status, value, reason, query, since, checkedAt, id);
    }

    public enum Status {
        /** Mesurée, et le seuil est tenu. */
        CONFORM,
        /** Mesurée, et le seuil est dépassé. */
        BREACHED,
        /** Prometheus a répondu, mais sans mesure exploitable, ou sous le plancher de couverture. */
        INCONCLUSIVE,
        /** Prometheus n'a pas pu être lu : cela ne dit rien du composant. */
        UNKNOWN,
        /** L'exigence ne se traduit pas en requête : elle n'est pas supervisée. */
        UNSUPPORTED
    }
}
