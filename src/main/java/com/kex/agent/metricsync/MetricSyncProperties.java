// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Réconciliation des propositions ARGOS approuvées vers Kafka SQL Explorer (A2.6). Éteinte par
 * défaut : elle écrit dans un autre système.
 *
 * @param explorerUrl   l'Explorer qui mesure ; son point d'entrée {@code POST /api/mcp/metrics/reconcile}
 *                      doit être allumé ({@code explorer.mcp.metric-reconciliation})
 * @param token         le bearer MCP de cet Explorer, celui que le client MCP présente déjà
 * @param managedBy     le nom sous lequel Explorer marque les métriques gérées ; les dépréciations ne
 *                      touchent que les siennes
 * @param environment   l'environnement que cet Explorer observe ({@code prod}) : il choisit les topics
 *                      physiques et décide quelles ENF s'appliquent. Obligatoire, jamais deviné
 * @param interval      la cadence du cycle : appliquer, reprendre, vérifier, chercher la dérive
 * @param lockAtMostFor plafond du verrou du cycle, libéré seul si la réplique tombe
 */
@ConfigurationProperties("kex.agent.argos.sync")
public record MetricSyncProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("http://localhost:8080") String explorerUrl,
        @DefaultValue("") String token,
        @DefaultValue("argos") String managedBy,
        @DefaultValue("") String environment,
        @DefaultValue("10s") Duration timeout,
        @DefaultValue("5m") Duration interval,
        @DefaultValue("10m") Duration lockAtMostFor) {
}
