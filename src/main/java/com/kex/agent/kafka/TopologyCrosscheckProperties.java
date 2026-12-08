// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Le croisement entre les topics que le code d'un dépôt déclare (lus par MyArchitec) et ceux que
 * Kafka SQL Explorer voit dans le cluster. Désactivé par défaut : sans serveur MyArchitec, l'outil ne
 * ferait qu'échouer.
 *
 * @param enabled    offre l'outil {@code kafka_topology_crosscheck} aux conversations
 * @param connection la connexion MCP de MyArchitec
 * @param tool       l'outil de MyArchitec qui relève les surfaces du code
 * @param flowTool   l'outil de MyArchitec qui rend les flux par service et leurs groupes de
 *                   consommateurs ; vide, le croisement par service est omis
 * @param maxLagTopics nombre de topics dont les groupes sont relevés dans le cluster, un appel par topic
 */
@ConfigurationProperties("kex.agent.kafka.topology-crosscheck")
public record TopologyCrosscheckProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("myarchitec") String connection,
        @DefaultValue("extract_spec_surfaces") String tool,
        @DefaultValue("kafka_flow_graph") String flowTool,
        @DefaultValue("20") int maxLagTopics) {
}
