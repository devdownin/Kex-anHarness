// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import org.springframework.util.StringUtils;

/**
 * Motif d'un refus humain sur une décision gouvernée.
 *
 * @param reason   motif libre conservé dans l'audit : un refus sans raison ne s'explique plus
 * @param category catégorie structurée optionnelle ({@code argos-rejection-feedback/v1}),
 *                 {@code null} pour rester compatible avec les appelants historiques
 */
public record RejectionRequest(String reason, RejectionCategory category) {

    public RejectionRequest(String reason) {
        this(reason, null);
    }

    /**
     * Inscrit la catégorie en tête du motif stocké dans la piste d'audit immuable sans modifier le
     * format de chaîne d'audit ni casser les lecteurs existants.
     */
    String formattedReason() {
        if (category == null) {
            return reason;
        }
        String text = StringUtils.hasText(reason) ? reason.trim() : category.label();
        String prefix = "[" + category.name() + "]";
        return text.startsWith(prefix) ? text : prefix + " " + text;
    }
}
