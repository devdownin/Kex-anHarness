// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Ce que Kex envoie à Kafka SQL Explorer et ce qu'il en lit pour réconcilier des métriques
 * ({@code POST /api/mcp/metrics/reconcile}, ARGOS A2.5). Écrit une fois ici, pour que le futur
 * client (A2.6) et le contrat vivant ({@code KafkaExplorerMetricReconciliationContractTest})
 * lisent les mêmes champs : un champ renommé côté Explorer échoue le contrat avant d'atteindre
 * une réconciliation.
 *
 * <p>Les champs inconnus sont ignorés — Explorer peut en ajouter sans rien casser ; un champ lu qui
 * disparaît reste {@code null}, et c'est le contrat qui le refuse.
 */
public final class MetricReconciliationContract {

    public static final String PATH = "/api/mcp/metrics/reconcile";
    public static final String COMMAND_ID_HEADER = "X-Command-Id";
    /** Ce qu'une commande a produit, côté Explorer. {@code UNCHANGED} : un rejeu du même identifiant. */
    public static final Set<String> RESULTS = Set.of("CREATED", "UPDATED", "STATE_CHANGED", "UNCHANGED", "REJECTED");
    /** Les états qu'une commande peut demander ; les deux autres sont des observations d'Explorer. */
    public static final Set<String> DECLARABLE_STATES = Set.of("ACTIVE", "DEPRECATED", "NOT_APPLICABLE");
    public static final Set<String> STATES = Set.of("ACTIVE", "DEPRECATED", "NOT_APPLICABLE", "UNAVAILABLE",
            "SOURCE_LOST");

    private MetricReconciliationContract() {
    }

    /** Un lot, sous un seul identifiant de commande porté par l'en-tête. */
    public record Request(String managedBy, List<Command> commands) {
    }

    /**
     * @param metric la définition, un modèle seulement ({@code templateType}, {@code templateParams}) ;
     *               {@code null} pour un simple changement d'état
     */
    public record Command(String externalKey, String state, Map<String, Object> metric) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Response(String commandId, List<Outcome> outcomes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Outcome(String externalKey, String metricId, String result, String state, String commandId,
                          String error) {
    }

    /** Le marqueur qu'Explorer pose sur une métrique gérée, relu par {@code GET /api/metrics}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Management(String managedBy, String externalKey, String state, String lastCommandId,
                             Long stateChangedAt) {
    }
}
