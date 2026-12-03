// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.List;

import com.kex.agent.supervision.Coverage;

/**
 * Une lecture relayée d'un outil de Kafka SQL Explorer : sa charge utile telle quelle, avec sa
 * couverture. L'agent n'en tire aucun verdict — c'est l'outil qui sait ce que vaut sa mesure.
 *
 * @param tool        l'outil appelé, pour que l'écran dise d'où vient ce qu'il montre
 * @param data        la charge utile, non retouchée ; {@code null} quand la lecture n'a pas abouti
 * @param unavailable ce qui a empêché la lecture, {@code null} quand elle a abouti
 */
public record KafkaReading(String tool, Object data, Coverage coverage, List<String> warnings,
                           boolean truncated, String unavailable) {

    public static KafkaReading unavailable(String tool, String reason) {
        return new KafkaReading(tool, null, Coverage.notReported(), List.of(), false, reason);
    }
}
