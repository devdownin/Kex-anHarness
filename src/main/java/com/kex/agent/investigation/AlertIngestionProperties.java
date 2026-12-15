// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Dépôt d'alertes par webhook (Évolution 3, lot 3a). Éteint par défaut, et sans effet tant que le
 * moteur d'investigation lui-même ({@code kex.agent.investigation.enabled}) l'est.
 *
 * @param enabled expose {@code POST /api/agent/investigations/alerts}
 * @param source source inscrite dans la clé de déduplication : deux Alertmanager distincts qui
 *               émettent la même alerte doivent se rapprocher, ou non, selon qu'ils partagent ce nom
 * @param autoRun lance la boucle d'investigation sur chaque investigation nouvelle, sans attendre un
 *                opérateur ; un doublon ou un signal corrélé ne relance rien
 * @param autoRunCooldown pas de lancement automatique si la même alerte a déjà ouvert une
 *                        investigation dans cette fenêtre : une investigation escaladée est close,
 *                        et une alerte toujours active la rouvrirait à chaque {@code repeat_interval}
 *                        d'Alertmanager, une boucle et ses jetons à chaque fois
 * @param maxAlerts au-delà, la requête est refusée en entier (413) plutôt que traitée en partie :
 *                  Alertmanager ne rejoue qu'une requête refusée, la partie ignorée serait perdue
 * @param ignoredLabels labels retirés du périmètre, donc de la clé de déduplication — un label qui
 *                      change à chaque envoi (un identifiant de réplique) ouvrirait sinon une
 *                      investigation par envoi
 */
@ConfigurationProperties("kex.agent.investigation.ingestion")
public record AlertIngestionProperties(@DefaultValue("false") boolean enabled,
                                       @DefaultValue("alertmanager") String source,
                                       @DefaultValue("false") boolean autoRun,
                                       @DefaultValue("6h") Duration autoRunCooldown,
                                       @DefaultValue("50") int maxAlerts,
                                       List<String> ignoredLabels) {
    public AlertIngestionProperties {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("kex.agent.investigation.ingestion.source ne peut pas être vide");
        }
        if (maxAlerts < 1) {
            throw new IllegalArgumentException("kex.agent.investigation.ingestion.max-alerts doit être positif");
        }
        if (autoRunCooldown == null || autoRunCooldown.isNegative()) {
            throw new IllegalArgumentException("kex.agent.investigation.ingestion.auto-run-cooldown doit être positive ou nulle");
        }
        ignoredLabels = ignoredLabels == null ? List.of() : List.copyOf(ignoredLabels);
    }
}
