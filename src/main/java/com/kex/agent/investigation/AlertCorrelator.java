// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Corrélation topologique et temporelle (ADR-08) : une alerte dont le périmètre touche celui d'une
 * investigation ouverte — même nœud, ou voisin direct dans la topologie déclarée — et qui arrive
 * dans la fenêtre est un signal de cette investigation, pas une seconde investigation. Sans
 * topologie déclarée, seul un nœud commun rapproche deux alertes : rien n'est supposé voisin.
 *
 * <p>Seuls les labels de {@code keys} désignent des nœuds ({@code service}, {@code topic}…) : un
 * label d'environnement comme {@code env=prod} est partagé par toutes les alertes de production, et
 * les rattacherait toutes à la première investigation ouverte.
 */
public final class AlertCorrelator {

    /** L'investigation qui reçoit le signal, et la raison du rattachement. */
    public record Match(Investigation investigation, String reason) {}

    private final TopologyGraph graph;
    private final Duration window;
    private final Set<String> keys;

    public static final Set<String> DEFAULT_KEYS = Set.of("service", "topic", "consumer_group", "database", "deployment");

    public AlertCorrelator(TopologyGraph graph, Duration window, Set<String> keys) {
        if (window == null || window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException("La fenêtre de corrélation doit être positive");
        }
        this.graph = graph == null ? TopologyGraph.EMPTY : graph;
        this.window = window;
        this.keys = keys == null || keys.isEmpty() ? DEFAULT_KEYS : Set.copyOf(keys);
    }

    /**
     * L'investigation ouverte la plus récente que cette alerte touche, dans la fenêtre. Les
     * investigations passées par un diagnostic ne reçoivent plus de signal : leur conclusion est
     * figée, un signal nouveau y passerait inaperçu.
     */
    public Optional<Match> correlate(Map<String, String> scope, Instant at, List<Investigation> candidates) {
        Set<String> nodes = nodes(scope);
        if (nodes.isEmpty()) return Optional.empty();
        return candidates.stream().filter(investigation -> !investigation.state().isTerminal())
                .filter(investigation -> investigation.diagnosis() == null)
                .filter(investigation -> !investigation.createdAt().isBefore(at.minus(window)))
                .sorted(Comparator.comparing(Investigation::createdAt).reversed())
                .map(investigation -> {
                    String reason = graph.relation(nodes, nodes(scopeOf(investigation)));
                    return reason == null ? null : new Match(investigation, reason);
                }).filter(java.util.Objects::nonNull).findFirst();
    }

    public Duration window() {
        return window;
    }

    static Map<String, String> scopeOf(Investigation investigation) {
        return EpisodicMemory.scope(investigation.alert());
    }

    /** Les valeurs des labels de périmètre topologique sont les nœuds : un service, un topic, un groupe, une base. */
    private Set<String> nodes(Map<String, String> scope) {
        Set<String> nodes = new LinkedHashSet<>();
        if (scope != null) {
            scope.forEach((key, value) -> {
                if (keys.contains(key) && value != null && !value.isBlank()) nodes.add(value);
            });
        }
        return nodes;
    }
}
