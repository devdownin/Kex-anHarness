// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Réglages du client A2A v1.0.1 et du registre d'agents distants.
 *
 * <p>Aucun appel réseau n'est effectué au démarrage : les Agent Cards sont récupérées à la demande.
 */
@ConfigurationProperties("kex.a2a.client")
public record A2aClientProperties(
        @DefaultValue("kex-anharness") String selfAgentId,
        @DefaultValue("30s") Duration requestTimeout,
        @DefaultValue("262144") int maxResponseBytes,
        @DefaultValue("1") int maxDepth,
        @DefaultValue("false") boolean allowPrivateNetwork,
        @DefaultValue List<String> allowedPrivateHosts,
        @DefaultValue(".kex/a2a-agents.enc") String storagePath,
        String storageKey,
        @DefaultValue("10m") Duration streamTimeout,
        @DefaultValue(".kex/a2a-delegations.json") String delegationsPath) {

    @ConstructorBinding
    public A2aClientProperties {
        selfAgentId = (selfAgentId == null || selfAgentId.isBlank()) ? "kex-anharness" : selfAgentId.trim();
        allowedPrivateHosts = allowedPrivateHosts == null ? List.of() : List.copyOf(allowedPrivateHosts);
        storagePath = (storagePath == null || storagePath.isBlank()) ? ".kex/a2a-agents.enc" : storagePath;
        storageKey = storageKey == null ? "" : storageKey;
        // Durée totale d'un flux SSE, réception du corps comprise : le délai de requête du client
        // HTTP ne couvre que l'attente des en-têtes, et un pair qui envoie un octet par minute
        // tiendrait sinon le thread indéfiniment.
        streamTimeout = streamTimeout == null ? Duration.ofMinutes(10) : streamTimeout;
        // Vide : les délégations restent en mémoire (tests, instance jetable). Hors shared-memory,
        // c'est sinon le seul endroit où elles survivent à un redémarrage.
        delegationsPath = delegationsPath == null ? "" : delegationsPath.trim();
        if (streamTimeout.isZero() || streamTimeout.isNegative()) {
            throw new IllegalArgumentException("kex.a2a.client.stream-timeout doit être positif");
        }
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("kex.a2a.client.request-timeout doit être positif");
        }
        if (maxResponseBytes < 1024 || maxResponseBytes > 10_485_760) {
            throw new IllegalArgumentException("kex.a2a.client.max-response-bytes doit être compris entre 1024 et 10485760");
        }
        if (maxDepth < 1 || maxDepth > 8) {
            throw new IllegalArgumentException("kex.a2a.client.max-depth doit être compris entre 1 et 8");
        }
    }

    /** Mêmes réglages, durée de flux par défaut (10 min). */
    public A2aClientProperties(String selfAgentId, Duration requestTimeout, int maxResponseBytes, int maxDepth,
                               boolean allowPrivateNetwork, List<String> allowedPrivateHosts, String storagePath,
                               String storageKey) {
        this(selfAgentId, requestTimeout, maxResponseBytes, maxDepth, allowPrivateNetwork, allowedPrivateHosts,
                storagePath, storageKey, Duration.ofMinutes(10), "");
    }

    public A2aClientProperties(String selfAgentId, Duration requestTimeout, int maxResponseBytes, int maxDepth,
                               boolean allowPrivateNetwork, List<String> allowedPrivateHosts, String storagePath,
                               String storageKey, Duration streamTimeout) {
        this(selfAgentId, requestTimeout, maxResponseBytes, maxDepth, allowPrivateNetwork, allowedPrivateHosts,
                storagePath, storageKey, streamTimeout, "");
    }

    public static A2aClientProperties defaults() {
        return new A2aClientProperties("kex-anharness", Duration.ofSeconds(30), 262_144, 1,
                false, List.of(), ".kex/a2a-agents.enc", "");
    }
}
