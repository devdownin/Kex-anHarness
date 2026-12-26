// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mémoire sémantique, partie déclarée (§5.4) : services, topics, groupes de consommateurs et
 * dépendances, tels que l'exploitant les écrit ({@code kex.agent.investigation.topology.services}).
 * Kafka ne tient aucun registre de producteurs ni de dépendances aval : c'est ici qu'ils sont dits,
 * et nulle part inventés. Ce que le broker sait (partitions, groupes réellement présents) est
 * observé à part, par {@link TopologyObserver}.
 *
 * <p>Le graphe est non orienté pour la corrélation — un voisin direct est un voisin, dans un sens ou
 * dans l'autre — et garde le sens des arêtes pour la vue d'un topic.
 */
public final class TopologyGraph {

    /** Un service déclaré et ce qu'il touche. */
    public record Service(String owner, List<String> produces, List<String> consumes,
                          List<String> consumerGroups, List<String> dependsOn) {
        public Service {
            produces = produces == null ? List.of() : List.copyOf(produces);
            consumes = consumes == null ? List.of() : List.copyOf(consumes);
            consumerGroups = consumerGroups == null ? List.of() : List.copyOf(consumerGroups);
            dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        }
    }

    /** Ce qu'on déclare d'un topic : qui le produit, et qui le consomme sous quel groupe. */
    public record TopicView(String topic, List<String> producers, List<Consumer> consumers) {}

    public record Consumer(String consumerGroup, String service, List<String> downstreamDependencies) {}

    public static final TopologyGraph EMPTY = new TopologyGraph(Map.of());

    private final Map<String, Service> services;
    private final Map<String, Set<String>> adjacency = new LinkedHashMap<>();

    public TopologyGraph(Map<String, Service> services) {
        this.services = services == null ? Map.of() : Map.copyOf(services);
        this.services.forEach((name, service) -> {
            node(name);
            service.produces().forEach(topic -> link(name, topic));
            service.consumes().forEach(topic -> link(name, topic));
            service.consumerGroups().forEach(group -> {
                link(name, group);
                service.consumes().forEach(topic -> link(group, topic));
            });
            service.dependsOn().forEach(dependency -> link(name, dependency));
        });
    }

    public boolean isEmpty() {
        return services.isEmpty();
    }

    public boolean contains(String node) {
        return node != null && adjacency.containsKey(node);
    }

    /** Voisins directs d'un nœud, dans les deux sens ; vide pour un nœud inconnu. */
    public Set<String> neighbours(String node) {
        return node == null ? Set.of() : Set.copyOf(adjacency.getOrDefault(node, Set.of()));
    }

    /**
     * Voisinage borné à {@code maxHops} sauts (parcours en largeur) à partir de {@code seeds} :
     * rend chaque nœud atteint avec sa distance minimale ({@code 1..maxHops}), sans inclure les
     * graines elles-mêmes. Sert la propagation topologique dans la mémoire épisodique.
     */
    public Map<String, Integer> neighbourhood(Collection<String> seeds, int maxHops) {
        if (seeds == null || seeds.isEmpty() || maxHops < 1 || adjacency.isEmpty()) {
            return Map.of();
        }
        Set<String> visited = new LinkedHashSet<>();
        List<String> frontier = new java.util.ArrayList<>();
        for (String seed : seeds) {
            if (seed != null && adjacency.containsKey(seed) && visited.add(seed)) {
                frontier.add(seed);
            }
        }
        Map<String, Integer> reached = new LinkedHashMap<>();
        for (int hop = 1; hop <= maxHops && !frontier.isEmpty(); hop++) {
            List<String> next = new java.util.ArrayList<>();
            for (String node : frontier) {
                for (String neighbour : neighbours(node)) {
                    if (visited.add(neighbour)) {
                        reached.put(neighbour, hop);
                        next.add(neighbour);
                    }
                }
            }
            frontier = next;
        }
        return Map.copyOf(reached);
    }

    /**
     * Ce qui relie deux périmètres : un nœud commun, sinon un couple de voisins directs ; {@code null}
     * s'ils ne se touchent pas. Les valeurs inconnues du graphe ne comptent que si elles sont égales.
     */
    public String relation(Collection<String> first, Collection<String> second) {
        for (String node : first) {
            if (second.contains(node)) return "périmètre commun : " + node;
        }
        for (String node : first) {
            for (String neighbour : neighbours(node)) {
                if (second.contains(neighbour)) return "voisins directs : " + node + " — " + neighbour;
            }
        }
        return null;
    }

    /** Producteurs déclarés et consommateurs (groupe, service, dépendances aval) d'un topic. */
    public TopicView topic(String topic) {
        List<String> producers = services.entrySet().stream().filter(e -> e.getValue().produces().contains(topic))
                .map(Map.Entry::getKey).toList();
        List<Consumer> consumers = services.entrySet().stream().filter(e -> e.getValue().consumes().contains(topic))
                .flatMap(e -> (e.getValue().consumerGroups().isEmpty() ? List.<String>of((String) null)
                        : e.getValue().consumerGroups()).stream()
                        .map(group -> new Consumer(group, e.getKey(), e.getValue().dependsOn())))
                .toList();
        return new TopicView(topic, producers, consumers);
    }

    /** Les services déclarés, triés par nom. */
    public List<String> serviceNames() {
        return services.keySet().stream().sorted().toList();
    }

    /** Les topics qu'au moins un service déclare produire ou consommer, triés. */
    public List<String> topics() {
        return services.values().stream()
                .flatMap(service -> java.util.stream.Stream.concat(service.produces().stream(), service.consumes().stream()))
                .distinct().sorted().toList();
    }

    public Service service(String name) {
        return name == null ? null : services.get(name);
    }

    /** Le service qui consomme sous ce groupe, s'il est déclaré. */
    public String serviceOfGroup(String group) {
        return services.entrySet().stream().filter(e -> e.getValue().consumerGroups().contains(group))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    private void node(String name) {
        adjacency.computeIfAbsent(name, ignored -> new LinkedHashSet<>());
    }

    private void link(String a, String b) {
        if (a == null || b == null || a.equals(b)) return;
        node(a);
        node(b);
        adjacency.get(a).add(b);
        adjacency.get(b).add(a);
    }
}
