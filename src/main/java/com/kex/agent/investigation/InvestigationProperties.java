// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Réglages du moteur d'investigation (Évolution 3, Phase 1). Éteint par défaut : rien n'est construit
 * tant que {@code kex.agent.investigation.enabled} vaut {@code false}.
 *
 * @param budget budget par défaut d'une investigation (§6.2)
 * @param tenants budget propre à un locataire, qui remplace le défaut champ par champ quand il est écrit
 * @param documentaryTools outils dont la sortie oriente sans prouver (§5.3)
 * @param toolMapping table ADR-06 rôle → outils réels ; vide, celle de Kafka SQL Explorer
 * @param readOnlyTools noms exposés des outils N0 que la boucle peut appeler ; vide, aucune collecte
 * @param actionRisks niveau des outils d'action qu'une proposition peut nommer ; un outil absent est N3
 * @param maxRounds tours de collecte avant escalade
 * @param memory mémoire épisodique : emplacement et rétention
 */
@ConfigurationProperties("kex.agent.investigation")
public record InvestigationProperties(@DefaultValue("false") boolean enabled,
                                      @DefaultValue(".kex/investigations") String storePath,
                                      @DefaultValue("0.85") double confidenceThreshold,
                                      Budget budget,
                                      Map<String, Budget> tenants,
                                      @DefaultValue({"memory.search_similar_incidents", "memory.get_validated_runbook",
                                              "spectra_search", "spectra_list_documents", "spectra_preview_document"})
                                      List<String> documentaryTools,
                                      Map<String, List<String>> toolMapping,
                                      List<String> readOnlyTools,
                                      Map<String, RiskLevel> actionRisks,
                                      @DefaultValue("3") int maxRounds,
                                      Memory memory) {

    /**
     * @param storePath un fichier par incident sur une instance unique ; en base sous {@code shared-memory}
     * @param retention au-delà, un incident n'est plus rendu et il est purgé
     */
    public record Memory(String storePath, Duration retention) {
        public Memory {
            storePath = storePath == null || storePath.isBlank() ? ".kex/incidents" : storePath;
            retention = retention == null ? Duration.ofDays(365) : retention;
            if (retention.isNegative() || retention.isZero()) {
                throw new IllegalArgumentException("kex.agent.investigation.memory.retention doit être positive");
            }
        }
    }

    /** Plafonds écrits ; un champ absent reprend celui du niveau au-dessus. */
    public record Budget(Integer maxToolCalls, Long maxTokens, Duration maxDuration) {}

    public InvestigationProperties {
        budget = budget == null ? new Budget(null, null, null) : budget;
        tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
        documentaryTools = documentaryTools == null ? List.of() : List.copyOf(documentaryTools);
        toolMapping = toolMapping == null ? Map.of() : Map.copyOf(toolMapping);
        readOnlyTools = readOnlyTools == null ? List.of() : List.copyOf(readOnlyTools);
        actionRisks = actionRisks == null ? Map.of() : Map.copyOf(actionRisks);
        memory = memory == null ? new Memory(null, null) : memory;
        if (maxRounds < 1) throw new IllegalArgumentException("kex.agent.investigation.max-rounds doit valoir au moins 1");
    }

    /**
     * Niveau de chaque outil connu : N0 pour la liste blanche de lecture, le niveau déclaré pour une
     * action. Un outil déclaré dans les deux garde son niveau d'action : la lecture seule ne se
     * présume pas.
     */
    public Map<String, RiskLevel> risks() {
        Map<String, RiskLevel> risks = new java.util.LinkedHashMap<>();
        readOnlyTools.forEach(tool -> risks.put(tool, RiskLevel.N0));
        risks.putAll(actionRisks);
        return Map.copyOf(risks);
    }

    /** Budget effectif d'un locataire : le sien, puis celui par défaut, puis {@link InvestigationBudget#DEFAULT}. */
    public InvestigationBudget budgetFor(String tenant) {
        InvestigationBudget base = merge(budget, InvestigationBudget.DEFAULT);
        Budget own = tenants.get(tenant);
        return own == null ? base : merge(own, base);
    }

    public SreToolMapping mapping() {
        return toolMapping.isEmpty() ? SreToolMapping.KAFKA_EXPLORER : new SreToolMapping(toolMapping);
    }

    private static InvestigationBudget merge(Budget written, InvestigationBudget fallback) {
        return new InvestigationBudget(
                written.maxToolCalls() == null ? fallback.maxToolCalls() : written.maxToolCalls(),
                written.maxTokens() == null ? fallback.maxTokens() : written.maxTokens(),
                written.maxDuration() == null ? fallback.maxDuration() : written.maxDuration());
    }
}
