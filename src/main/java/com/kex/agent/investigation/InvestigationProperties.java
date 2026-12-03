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
                                      Map<String, List<String>> toolMapping) {

    /** Plafonds écrits ; un champ absent reprend celui du niveau au-dessus. */
    public record Budget(Integer maxToolCalls, Long maxTokens, Duration maxDuration) {}

    public InvestigationProperties {
        budget = budget == null ? new Budget(null, null, null) : budget;
        tenants = tenants == null ? Map.of() : Map.copyOf(tenants);
        documentaryTools = documentaryTools == null ? List.of() : List.copyOf(documentaryTools);
        toolMapping = toolMapping == null ? Map.of() : Map.copyOf(toolMapping);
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
