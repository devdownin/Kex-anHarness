// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

/**
 * Niveau de risque d'une action ou d'un outil, matrice N0–N3 de {@code docs/EVOLUTION-3-AIOPS-ROADMAP.md}.
 * Le niveau décide du régime, jamais la confiance du modèle : une action N2 attend un humain même
 * avec un diagnostic certain, et une action N3 n'est jamais exécutée par l'agent.
 */
public enum RiskLevel {

    /** Lecture seule : métriques, journaux, traces, topologie, {@code EXPLAIN}. */
    N0,

    /** Faible risque et réversible : purge d'un cache local, changement de niveau de journal. */
    N1,

    /** Risque modéré : arrêt d'une session SQL, redémarrage d'un déploiement. Approbation requise. */
    N2,

    /** Risque critique : purge d'un topic, altération de schéma, suppression. Interdit à l'agent. */
    N3;

    public boolean readOnly() {
        return this == N0;
    }

    /** Vrai pour N2 : l'action ne part qu'après une approbation humaine et avec un plan de retour arrière. */
    public boolean requiresApproval() {
        return this == N2;
    }

    /** Vrai pour N3 : l'agent ne l'exécute jamais, même approuvée ; l'opérateur agit hors agent. */
    public boolean forbiddenToAgent() {
        return this == N3;
    }
}
