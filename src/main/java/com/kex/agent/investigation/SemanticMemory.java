// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mémoire sémantique (§5.4) : la topologie déclarée, complétée de ce que le broker observe. Chaque
 * élément dit d'où il vient ({@code declared}, {@code observed} ou les deux) : un consommateur déclaré
 * que le broker ne voit pas, ou l'inverse, est une information pour l'enquête, pas une erreur à
 * lisser.
 */
public final class SemanticMemory {

    private final TopologyGraph graph;
    private final TopologyObserver observer;

    public SemanticMemory(TopologyGraph graph, TopologyObserver observer) {
        this.graph = graph == null ? TopologyGraph.EMPTY : graph;
        this.observer = observer == null ? TopologyObserver.DISABLED : observer;
    }

    public TopologyGraph graph() {
        return graph;
    }

    /** Vue d'un topic : partitions, producteurs, consommateurs et dépendances aval, avec leur origine. */
    public Map<String, Object> topic(String topic) {
        TopologyGraph.TopicView declared = graph.topic(topic);
        TopologyObserver.Observed observed = observer.observe(topic);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("topic", topic);
        view.put("partitions", observed.partitions());
        view.put("producers", declared.producers().stream().map(service -> Map.of("service", service, "origin", "declared"))
                .toList());
        List<Map<String, Object>> consumers = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (TopologyGraph.Consumer consumer : declared.consumers()) {
            boolean onBroker = consumer.consumerGroup() != null && observed.consumerGroups().containsKey(consumer.consumerGroup());
            if (consumer.consumerGroup() != null) seen.add(consumer.consumerGroup());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("consumer_group", consumer.consumerGroup());
            row.put("service", consumer.service());
            row.put("downstream_dependencies", consumer.downstreamDependencies());
            row.put("verdict", onBroker ? observed.consumerGroups().get(consumer.consumerGroup()) : null);
            row.put("origin", onBroker ? "declared+observed" : "declared");
            consumers.add(row);
        }
        observed.consumerGroups().forEach((group, verdict) -> {
            if (seen.contains(group)) return;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("consumer_group", group);
            row.put("service", graph.serviceOfGroup(group));
            row.put("downstream_dependencies", List.of());
            row.put("verdict", verdict);
            row.put("origin", "observed");
            consumers.add(row);
        });
        view.put("consumers", consumers);
        List<String> notObserved = new ArrayList<>(observed.notObserved());
        notObserved.add("rétention : non rendue par kex_describe_topic");
        if (declared.producers().isEmpty()) notObserved.add("producteurs : aucun déclaré, et Kafka n'en tient pas de registre");
        view.put("not_observed", notObserved);
        return view;
    }

    /** Vue d'un service : ce qu'il produit, consomme, sous quels groupes, et de quoi il dépend. */
    public Map<String, Object> service(String name) {
        TopologyGraph.Service service = graph.service(name);
        if (service == null) return null;
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("service", name);
        view.put("owner", service.owner());
        view.put("produces", service.produces());
        view.put("consumes", service.consumes());
        view.put("consumer_groups", service.consumerGroups());
        view.put("depends_on", service.dependsOn());
        view.put("neighbours", graph.neighbours(name).stream().sorted().toList());
        view.put("origin", "declared");
        return view;
    }
}
