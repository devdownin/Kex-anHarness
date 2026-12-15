// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Réception des manifestes de supervision ARGOS (A2.1). Éteinte par défaut : une installation
 * existante ne se met pas à lire un dépôt ni un topic qu'on ne lui a pas désignés.
 *
 * @param repositoryUrl     adresse du dépôt des manifestes (service {@code manifests} de la pile
 *                          Argos, {@code http://manifests:8080}). Vide : ni rattrapage ni événement,
 *                          seul le {@code POST} reçoit
 * @param catchUpOnStartup  relire le dépôt au démarrage : c'est ce qui rattrape un merge publié
 *                          pendant un arrêt de Kex
 * @param lockAtMostFor     plafond du verrou du rattrapage, libéré seul si la réplique tombe
 */
@ConfigurationProperties("kex.agent.argos.manifests")
public record ManifestProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String repositoryUrl,
        @DefaultValue("10s") Duration repositoryTimeout,
        @DefaultValue("true") boolean catchUpOnStartup,
        @DefaultValue("10m") Duration lockAtMostFor,
        @DefaultValue Events events) {

    /**
     * @param bootstrapServers le cluster qui porte le topic ; obligatoire quand {@code enabled}
     * @param retryBackoff     pause avant de relire un événement dont le manifeste n'a pas pu être lu
     */
    public record Events(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("") String bootstrapServers,
            @DefaultValue("argos.manifests.published") String topic,
            @DefaultValue("kex-argos-manifests") String groupId,
            @DefaultValue("5s") Duration pollTimeout,
            @DefaultValue("30s") Duration retryBackoff) {
    }

    boolean hasRepository() {
        return repositoryUrl != null && !repositoryUrl.isBlank();
    }
}
