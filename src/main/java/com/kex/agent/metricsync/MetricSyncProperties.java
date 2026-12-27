// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.time.Duration;

import com.kex.agent.config.McpAuthProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Réconciliation des propositions ARGOS approuvées vers Kafka SQL Explorer (A2.6). Éteinte par
 * défaut : elle écrit dans un autre système.
 *
 * @param explorerUrl   l'Explorer qui mesure ; son point d'entrée {@code POST /api/mcp/metrics/reconcile}
 *                      doit être allumé ({@code explorer.mcp.metric-reconciliation})
 * @param token         le bearer MCP statique de cet Explorer, celui que le client MCP présente déjà
 * @param clientCredentials à la place de {@code token} : jeton de courte durée obtenu par
 *                      {@code client_credentials} (A4.1), pour un Explorer en {@code auth-mode: oauth2}.
 *                      La réconciliation est un appel non-GET sous {@code /api/mcp/**} : la portée
 *                      demandée doit être celle d'administration d'Explorer ({@code mcp.admin}).
 *                      Exclusif de {@code token}
 * @param managedBy     le nom sous lequel Explorer marque les métriques gérées ; les dépréciations ne
 *                      touchent que les siennes
 * @param environment   l'environnement que cet Explorer observe ({@code prod}) : il choisit les topics
 *                      physiques et décide quelles ENF s'appliquent. Obligatoire, jamais deviné
 * @param interval      la cadence du cycle : appliquer, reprendre, vérifier, chercher la dérive
 * @param lockAtMostFor plafond du verrou du cycle, libéré seul si la réplique tombe
 * @param syncProcesses pousse aussi les processus déclarés dans les {@code flow_links} d'une
 *                      proposition approuvée vers la supervision des processus d'Argos Supervisor
 *                      (éteint par défaut)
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
        @DefaultValue("10m") Duration lockAtMostFor,
        McpAuthProperties.ClientCredentials clientCredentials,
        @DefaultValue("false") boolean syncProcesses) {

    @ConstructorBinding
    public MetricSyncProperties {
        if (clientCredentials != null && token != null && !token.isBlank()) {
            // Deux sources de jeton : laquelle part dépendrait de l'ordre du code, pas de l'exploitant.
            throw new IllegalArgumentException(
                    "kex.agent.argos.sync : token et client-credentials sont exclusifs, n'en garder qu'un");
        }
        if (clientCredentials != null && (isBlank(clientCredentials.tokenUri()) || isBlank(clientCredentials.clientId()))) {
            throw new IllegalArgumentException(
                    "kex.agent.argos.sync.client-credentials : token-uri et client-id sont obligatoires");
        }
    }

    public MetricSyncProperties(boolean enabled, String explorerUrl, String token, String managedBy,
                                String environment, Duration timeout, Duration interval, Duration lockAtMostFor) {
        this(enabled, explorerUrl, token, managedBy, environment, timeout, interval, lockAtMostFor, null, false);
    }

    public MetricSyncProperties(boolean enabled, String explorerUrl, String token, String managedBy,
                                String environment, Duration timeout, Duration interval, Duration lockAtMostFor,
                                McpAuthProperties.ClientCredentials clientCredentials) {
        this(enabled, explorerUrl, token, managedBy, environment, timeout, interval, lockAtMostFor, clientCredentials, false);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
