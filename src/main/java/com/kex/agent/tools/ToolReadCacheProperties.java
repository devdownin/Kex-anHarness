// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Cache partagé des résultats d'outils en lecture seule, devant les appels que le modèle fait (voir
 * {@link ToolReadCache}).
 *
 * <p>Éteint par défaut, et sans aucun outil listé : un outil n'est servi depuis le cache que si
 * l'exploitant l'a nommé ici avec sa durée. Kex ne sait pas lui-même qu'un outil MCP est sans effet —
 * le servir depuis le cache sauterait l'effet —, et la durée acceptable dépend de ce que l'outil
 * mesure : une liste de topics change rarement, un retard de consommateur change à chaque seconde.
 *
 * @param ttl          durée par outil, sous son nom simple ({@code kex_list_topics}) ou qualifié par sa
 *                     connexion ({@code kafka_explorer__kex_list_topics}, prioritaire). {@code 0s} :
 *                     une lecture déclarée qu'on ne garde jamais. Un outil absent de la table n'est
 *                     jamais servi, et son appel vide ce que le cache tient de sa connexion — rien ne
 *                     dit qu'il est sans effet.
 * @param bypassTasks  profils de tâche qui lisent toujours la source. La supervision ({@code DIAGNOSTIC})
 *                     et les automatisations ({@code TRIAGE}) concluent sur l'état présent : une mesure
 *                     servie depuis le cache y affirmerait un état qui a pu changer.
 */
@ConfigurationProperties("kex.agent.tools.read-cache")
@Validated
public record ToolReadCacheProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("1000") @Positive int maxEntries,
        @DefaultValue("200000") @Positive int maxResultCharacters,
        @DefaultValue({"DIAGNOSTIC", "TRIAGE"}) Set<String> bypassTasks,
        @DefaultValue Map<String, Duration> ttl) {

    public ToolReadCacheProperties {
        bypassTasks = bypassTasks == null ? Set.of() : Set.copyOf(bypassTasks);
        ttl = ttl == null ? Map.of() : Map.copyOf(ttl);
        ttl.forEach((tool, duration) -> {
            if (duration == null || duration.isNegative()) {
                throw new IllegalArgumentException("Durée de cache invalide pour l'outil " + tool);
            }
        });
    }

    public static ToolReadCacheProperties disabled() {
        return new ToolReadCacheProperties(false, 1000, 200_000, Set.of("DIAGNOSTIC", "TRIAGE"), Map.of());
    }
}
