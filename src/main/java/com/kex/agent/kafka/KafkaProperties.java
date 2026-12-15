// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Vue technique Kafka, adossée aux outils de Kafka SQL Explorer.
 *
 * <p>Les noms d'outils sont configurables et non codés en dur : l'agent peut être branché sur un
 * autre serveur MCP, et une vue qui échoue en nommant l'outil attendu se règle, là où une vue qui
 * échoue en silence se contourne.
 *
 * @param connection      clé de connexion MCP à interroger. Vide, la vue se déclare non configurée au
 *                        lieu d'afficher un écran vide qu'on lirait comme « aucun topic »
 * @param sqlValidateTool outil MCP en lecture seule chargé de valider la syntaxe et le schéma d'une
 *                        requête SQL générée par l'assistant Flink SQL. Vide par défaut : la validation
 *                        se déclare {@code UNAVAILABLE} sans jamais affirmer qu'une requête est valide
 * @param activityTool    outil qui distingue activité, silence et mesure incomplète d'un topic
 * @param dlqTool         outil qui mesure une file d'erreurs contre son topic source
 * @param clusterHealthTool outil qui rend brokers et partitions hors ligne ou sous-répliquées
 * @param catchUpTool     outil qui projette l'instant de rattrapage d'un groupe aux débits mesurés
 * @param lagTrendTool    outil qui compare le lag d'un groupe à son relevé complet précédent
 * @param changesTool     outil qui liste les changements Kafka observés sur des topics depuis un instant
 * @param deploymentsTool outil qui liste les déploiements applicatifs que la CI/CD publie dans un topic
 *                        déclaré côté serveur MCP. Kafka n'en tient aucune trace : sans source déclarée,
 *                        l'outil répond {@code NOT_CONFIGURED} et la console le dit
 */
@ConfigurationProperties("kex.agent.kafka")
@Validated
public record KafkaProperties(

        @DefaultValue("kafka-explorer") String connection,

        @DefaultValue("kex_list_topics") String topicsTool,

        @DefaultValue("kex_consumer_lag") String lagTool,

        /** Plafond passé à l'outil ; il applique le sien, plus bas, s'il en a un. */
        @DefaultValue("200") @Positive int maxTopics,

        @DefaultValue("") String sqlValidateTool,

        @DefaultValue("kex_topic_activity") String activityTool,

        @DefaultValue("kex_dlq_diagnosis") String dlqTool,

        @DefaultValue("kex_cluster_health") String clusterHealthTool,

        @DefaultValue("kex_catch_up_estimate") String catchUpTool,

        @DefaultValue("kex_consumer_lag_trend") String lagTrendTool,

        @DefaultValue("kex_recent_changes") String changesTool,

        @DefaultValue("kex_deployment_events") String deploymentsTool) {

    @ConstructorBinding
    public KafkaProperties {
    }

    public KafkaProperties(String connection, String topicsTool, String lagTool, int maxTopics) {
        this(connection, topicsTool, lagTool, maxTopics, "");
    }

    public KafkaProperties(String connection, String topicsTool, String lagTool, int maxTopics, String sqlValidateTool) {
        this(connection, topicsTool, lagTool, maxTopics, sqlValidateTool, "kex_topic_activity", "kex_dlq_diagnosis");
    }

    public KafkaProperties(String connection, String topicsTool, String lagTool, int maxTopics, String sqlValidateTool,
                           String activityTool, String dlqTool) {
        this(connection, topicsTool, lagTool, maxTopics, sqlValidateTool, activityTool, dlqTool,
                "kex_cluster_health", "kex_catch_up_estimate", "kex_consumer_lag_trend", "kex_recent_changes",
                "kex_deployment_events");
    }
}
