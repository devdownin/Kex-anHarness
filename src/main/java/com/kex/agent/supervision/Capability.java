// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

/** Les actions que l'agent peut recommander. Chacune se lie à un outil MCP par configuration. */
public enum Capability {

    NOTIFY,
    CREATE_INCIDENT,
    RESTART_CONSUMER,
    /** Ajouter ou ajuster des consommateurs, borné au nombre de partitions (précondition {@code replicas < partitions}). */
    SCALE_CONSUMERS,
    /** Suspendre une consommation lorsque la dépendance aval est indisponible et que l'application le supporte. */
    PAUSE_CONSUMER,
    /** Reprendre une consommation préalablement suspendue. */
    RESUME_CONSUMER,
    /** Redémarrer un connecteur ou une tâche Kafka Connect en échec. */
    RESTART_CONNECTOR,
    /** Revenir à la version précédente d'un producteur ou consommateur après régression liée à un déploiement. */
    ROLLBACK_DEPLOYMENT,
    /** Rééquilibrer le cluster (ex. Cruise Control). Toujours soumis à validation humaine, jamais autonome. */
    REBALANCE_CLUSTER,
    REPLAY_MESSAGES,
    MODIFY_CONFIGURATION,
    /** Déclare l'état d'une source sur un système tiers (anomalie de gare). Arguments proposés, jamais automatique. */
    DECLARE_ANOMALY,
    /** Lève ce qu'une source avait déclaré sur un système tiers. Même régime que {@link #DECLARE_ANOMALY}. */
    CLEAR_ANOMALY;

    /**
     * Vrai pour les capacités structurellement cantonnées à la validation humaine : même déclarées
     * {@link Autonomy#AUTOMATIC} en politique, elles ne s'exécutent jamais sans approbation.
     */
    public boolean humanApprovalAlwaysRequired() {
        return this == REBALANCE_CLUSTER;
    }
}
