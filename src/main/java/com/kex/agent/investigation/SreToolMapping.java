// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Correspondance déclarative entre un rôle d'investigation et les noms d'outils qu'un serveur MCP
 * expose (ADR-06). Le moteur raisonne en rôles ({@code kafka.get_consumer_lag}) ; le serveur réel
 * peut nommer l'outil {@code kex_consumer_lag}. Un rôle sans outil réel est déclaré vide plutôt que
 * promis : c'est ce qui distingue « non mesurable ici » de « mesure en échec ».
 */
public final class SreToolMapping {

    /**
     * Table de départ pour Kafka SQL Explorer, celle du §5.5. Kafka ne tient pas de registre des
     * producteurs : la topologie vient de la mémoire sémantique, l'Explorer n'en fournit que les
     * consommateurs et les métadonnées du topic. {@code kex_dlq_replay} n'y figure pas : un rôle sert la
     * collecte, et l'écriture ne passe que par une action de supervision approuvée.
     */
    public static final SreToolMapping KAFKA_EXPLORER = new SreToolMapping(Map.of(
            "kafka.get_consumer_lag", List.of("kex_consumer_lag", "kex_consumer_lag_trend"),
            "kafka.inspect_consumer_group", List.of("kex_diagnose_consumer"),
            "kafka.estimate_catch_up", List.of("kex_catch_up_estimate"),
            "kafka.count_pending_business_keys", List.of("kex_pending_business_keys"),
            "kafka.verify_consumer_progress", List.of("kex_consumer_progress"),
            "kafka.get_cluster_health", List.of("kex_cluster_health"),
            "kafka.list_recent_changes", List.of("kex_recent_changes"),
            "deployments.list_recent", List.of("kex_deployment_events"),
            "memory.get_topology", List.of("kex_describe_topic", "kex_consumer_lag")));

    private final Map<String, List<String>> tools;

    public SreToolMapping(Map<String, List<String>> tools) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        (tools == null ? Map.<String, List<String>>of() : tools).forEach((role, names) -> {
            if (role == null || role.isBlank()) throw new IllegalArgumentException("Un rôle porte un nom");
            copy.put(role, names == null ? List.of() : List.copyOf(names));
        });
        this.tools = Map.copyOf(copy);
    }

    /** Outils réels qui servent ce rôle, dans l'ordre de préférence ; vide quand aucun ne le sert. */
    public List<String> toolsFor(String role) {
        return tools.getOrDefault(role, List.of());
    }

    public boolean covers(String role) {
        return !toolsFor(role).isEmpty();
    }

    /** Premier rôle servi par cet outil réel, s'il y en a un. */
    public Optional<String> roleOf(String tool) {
        return tools.entrySet().stream().filter(entry -> entry.getValue().contains(tool)).map(Map.Entry::getKey)
                .sorted().findFirst();
    }
}
