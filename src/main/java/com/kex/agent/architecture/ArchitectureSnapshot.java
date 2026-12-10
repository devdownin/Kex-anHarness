// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Le graphe attendu à un instant, assemblé depuis les manifestes en vigueur. Son identifiant dérive
 * des seuls manifestes utilisés : le même ensemble redonne le même instantané, et deux instantanés
 * différents se distinguent par les versions qu'ils ont lues.
 *
 * @param id         {@code sha256:} des couples (composant, commit, empreinte), triés
 * @param manifests  les versions de manifestes utilisées, triées par composant
 * @param topics     chaque topic logique avec ses producteurs et consommateurs déclarés, trié
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ArchitectureSnapshot(String id, Instant takenAt, List<ManifestRef> manifests, List<TopicNode> topics,
                                   List<Incompatibility> incompatibilities) {

    /** Une version de manifeste utilisée. */
    public record ManifestRef(String componentId, String commit, String contentHash) {
    }

    /** Un topic logique et qui le déclare. */
    public record TopicNode(String logicalTopic, List<Producer> producers, List<Consumer> consumers) {
    }

    public record Producer(String componentId, String eventType) {
    }

    public record Consumer(String componentId, String consumerGroup, String eventType) {
    }

    public long warnings() {
        return incompatibilities.stream().filter(i -> i.severity() == Incompatibility.Severity.WARNING).count();
    }
}
