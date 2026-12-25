// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Alerte et investigation quand une exigence n'est plus tenue. Éteinte par défaut, et sans effet tant que
 * le contrôle des exigences l'est.
 *
 * @param after           contrôles de suite nécessaires pour alerter, puis pour dire l'exigence de nouveau
 *                        tenue : un seul dépassement ne réveille personne
 * @param tenant          le locataire dont les opérateurs verront l'investigation. Par défaut celui de la
 *                        clé d'API historique
 * @param autoRun         lance la boucle d'investigation, donc des appels au modèle, sans attendre un opérateur
 * @param autoRunCooldown pas de second lancement automatique pour la même exigence dans cette fenêtre
 */
@ConfigurationProperties("kex.agent.argos.prometheus.alert")
public record RequirementAlertProperties(@DefaultValue("false") boolean enabled,
                                         @DefaultValue("3") int after,
                                         @DefaultValue("kex-agent-api") String tenant,
                                         @DefaultValue("false") boolean autoRun,
                                         @DefaultValue("6h") Duration autoRunCooldown) {

    public RequirementAlertProperties {
        if (after < 1) {
            throw new IllegalArgumentException("kex.agent.argos.prometheus.alert.after doit valoir au moins 1");
        }
        if (tenant == null || tenant.isBlank()) {
            throw new IllegalArgumentException("kex.agent.argos.prometheus.alert.tenant ne peut pas être vide");
        }
        if (autoRunCooldown == null || autoRunCooldown.isNegative()) {
            throw new IllegalArgumentException("kex.agent.argos.prometheus.alert.auto-run-cooldown doit être positive ou nulle");
        }
    }
}
