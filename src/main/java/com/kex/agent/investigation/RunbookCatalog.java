// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Catalogue déterministe de runbooks structurés consulté par {@link InvestigationRunner} lors de la
 * phase de collecte.
 *
 * <p>Ne déclenche jamais d'écriture : chaque étape prescrit des vérifications en lecture seule et
 * nomme éventuellement la capacité du catalogue éligible en sortie, sous contrôle de la politique
 * de supervision. Un runbook dépassant sa date de revue est explicitement marqué périmé dans le
 * guidage transmis au modèle.
 */
public final class RunbookCatalog {

    private final List<InvestigationRunbook> runbooks;

    public RunbookCatalog(List<InvestigationRunbook> runbooks) {
        this.runbooks = runbooks == null ? List.of() : List.copyOf(runbooks);
    }

    public static RunbookCatalog empty() {
        return new RunbookCatalog(List.of());
    }

    /**
     * Fusionne les runbooks Kafka par défaut avec des runbooks personnalisés (un même {@code id}
     * remplace la définition par défaut).
     */
    public static RunbookCatalog mergedWithDefaults(List<InvestigationRunbook> custom) {
        if (custom == null || custom.isEmpty()) {
            return defaultKafkaCatalog();
        }
        java.util.LinkedHashMap<String, InvestigationRunbook> merged = new java.util.LinkedHashMap<>();
        for (InvestigationRunbook rb : defaultKafkaCatalog().all()) {
            merged.put(rb.id(), rb);
        }
        for (InvestigationRunbook rb : custom) {
            if (rb != null) {
                merged.put(rb.id(), rb);
            }
        }
        return new RunbookCatalog(List.copyOf(merged.values()));
    }

    /** Nombre de runbooks dépassant leur durée maximale de fraîcheur à {@code today}. */
    public long staleCount(LocalDate today) {
        return runbooks.stream().filter(rb -> rb.isStale(today)).count();
    }

    /** Runbooks SRE Kafka par défaut alignés sur le catalogue d'actions Palier 1/2. */
    public static RunbookCatalog defaultKafkaCatalog() {
        LocalDate baselineReview = LocalDate.of(2027, 1, 2);
        return new RunbookCatalog(List.of(
                new InvestigationRunbook(
                        "RB-KAFKA-CONSUMER-LAG",
                        "Retard croissant de groupe consommateur Kafka",
                        List.of("lag", "consumer_lag", "retard", "consumer_stalled", "stalled"),
                        List.of(
                                new InvestigationRunbook.CheckStep(1,
                                        "Vérifier la santé du cluster et l'absence de partitions hors ligne ou sous-répliquées",
                                        "kex_cluster_health", true),
                                new InvestigationRunbook.CheckStep(2,
                                        "Mesurer le retard du groupe, sa tendance et la capacité de rattrapage",
                                        "kex_catch_up_estimate", true),
                                new InvestigationRunbook.CheckStep(3,
                                        "Corréler avec un déploiement récent ou un changement de configuration/partitions",
                                        "kex_deployment_events", false)),
                        "RESTART_CONSUMER / SCALE_CONSUMERS",
                        baselineReview,
                        InvestigationRunbook.DEFAULT_MAX_REVIEW_AGE_DAYS),
                new InvestigationRunbook(
                        "RB-KAFKA-REBALANCE-STORM",
                        "Rééquilibrages répétés d'un groupe consommateur Kafka",
                        List.of("rebalance", "rebalancing", "rééquilibrage", "group_coordinator"),
                        List.of(
                                new InvestigationRunbook.CheckStep(1,
                                        "Relever les arrivées/départs de membres et les changements récents du groupe",
                                        "kex_recent_changes", true),
                                new InvestigationRunbook.CheckStep(2,
                                        "Vérifier la santé des brokers et la charge du coordinateur",
                                        "kex_cluster_health", true),
                                new InvestigationRunbook.CheckStep(3,
                                        "Vérifier si un déploiement récent coïncide avec le début des rééquilibrages",
                                        "kex_deployment_events", false)),
                        "ROLLBACK_DEPLOYMENT",
                        baselineReview,
                        InvestigationRunbook.DEFAULT_MAX_REVIEW_AGE_DAYS),
                new InvestigationRunbook(
                        "RB-KAFKA-DLQ-SPIKE",
                        "Hausse de la file d'erreurs (DLQ) ou erreurs de traitement",
                        List.of("dlq", "dead_letter", "poison", "deserialization", "error_rate"),
                        List.of(
                                new InvestigationRunbook.CheckStep(1,
                                        "Corréler le début du pic DLQ avec un déploiement producteur ou consommateur",
                                        "kex_deployment_events", true),
                                new InvestigationRunbook.CheckStep(2,
                                        "Vérifier les changements récents de schéma, topic ou configuration",
                                        "kex_recent_changes", true),
                                new InvestigationRunbook.CheckStep(3,
                                        "Vérifier l'état du groupe consommateur et la rétention disponible avant pause éventuelle",
                                        "kex_cluster_health", false)),
                        "PAUSE_CONSUMER / ROLLBACK_DEPLOYMENT",
                        baselineReview,
                        InvestigationRunbook.DEFAULT_MAX_REVIEW_AGE_DAYS)
        ));
    }

    public List<InvestigationRunbook> all() {
        return runbooks;
    }

    /** Retourne les runbooks dont au moins un mot-clé correspond au contenu textuel de l'alerte. */
    public List<InvestigationRunbook> match(Map<String, Object> alert) {
        if (alert == null || alert.isEmpty() || runbooks.isEmpty()) {
            return List.of();
        }
        String haystack = flatten(alert).toLowerCase(Locale.ROOT);
        if (haystack.isBlank()) {
            return List.of();
        }
        return runbooks.stream()
                .filter(rb -> rb.triggerKeywords().stream()
                        .anyMatch(kw -> kw != null && !kw.isBlank()
                                && haystack.contains(kw.toLowerCase(Locale.ROOT))))
                .toList();
    }

    /**
     * Génère un bloc de guidage déterministe pour le prompt de collecte de
     * {@link InvestigationRunner}, ou une chaîne vide si aucun runbook ne correspond.
     */
    public String promptGuidance(Map<String, Object> alert, LocalDate today) {
        List<InvestigationRunbook> matched = match(alert);
        if (matched.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n\nRunbooks structurés applicables (lecture seule) :");
        for (InvestigationRunbook rb : matched) {
            sb.append("\n- ").append(rb.id()).append(" — ").append(rb.title());
            if (rb.isStale(today)) {
                sb.append(" [ATTENTION : runbook périmé, dernière revue le ")
                        .append(rb.lastReviewedAt() == null ? "inconnue" : rb.lastReviewedAt())
                        .append(" — vérifier la pertinence de chaque étape]");
            }
            for (InvestigationRunbook.CheckStep step : rb.steps()) {
                sb.append("\n  ").append(step.order()).append(". ")
                        .append(step.required() ? "[obligatoire] " : "[optionnel] ")
                        .append(step.description());
                if (step.recommendedTool() != null && !step.recommendedTool().isBlank()) {
                    sb.append(" (outil : `").append(step.recommendedTool()).append("`)");
                }
            }
            if (rb.eligibleCapability() != null && !rb.eligibleCapability().isBlank()) {
                sb.append("\n  Action catalogue éligible si confirmé : `").append(rb.eligibleCapability()).append('`');
            }
        }
        return sb.toString();
    }

    private static String flatten(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Map<?, ?> map) {
            StringBuilder sb = new StringBuilder();
            map.forEach((k, v) -> sb.append(' ').append(k).append(' ').append(flatten(v)));
            return sb.toString();
        }
        if (value instanceof Iterable<?> iterable) {
            StringBuilder sb = new StringBuilder();
            for (Object item : iterable) {
                sb.append(' ').append(flatten(item));
            }
            return sb.toString();
        }
        return String.valueOf(value);
    }
}
