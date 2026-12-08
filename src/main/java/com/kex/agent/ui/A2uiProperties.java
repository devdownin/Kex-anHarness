// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.time.Duration;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Les vues A2UI que le chat affiche sous une réponse, tirées des résultats d'outils.
 *
 * <p>Éteintes par défaut : A2UI 1.0 vient de paraître, et une vue qui s'ajoute à chaque réponse se
 * décide par installation, pas par surprise.
 */
@ConfigurationProperties("kex.ui.a2ui")
@Validated
public record A2uiProperties(
        /** Faux : aucun événement {@code surface} dans le flux, la réponse reste du texte seul. */
        @DefaultValue("false") boolean enabled,
        /** Lignes au plus par tableau ; au-delà, la vue dit combien sont masquées. */
        @DefaultValue("50") @Min(1) @Max(1000) int maxRows,
        /** Tableaux de détail (un par groupe) au plus dans une vue. */
        @DefaultValue("5") @Min(0) @Max(50) int maxTables,
        /**
         * Durée pendant laquelle les boutons d'une vue (rafraîchir, poursuivre) restent utilisables.
         * Ils sont gardés en mémoire : un redémarrage ou une autre instance les oublie, et la vue
         * répond alors « vue expirée » plutôt que de relancer un appel qu'elle ne connaît plus.
         */
        @DefaultValue("30m") Duration actionTtl) {

    public A2uiProperties {
        if (actionTtl == null || actionTtl.isNegative() || actionTtl.isZero()) {
            throw new IllegalArgumentException("kex.ui.a2ui.action-ttl doit être positive");
        }
    }
}
