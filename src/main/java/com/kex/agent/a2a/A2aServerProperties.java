// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Duration;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Réglages du serveur A2A v1.0.1 ({@code kex.a2a.server.enabled=false} par défaut).
 *
 * <p>{@code publicBaseUrl} est explicite : l'Agent Card ne fait jamais confiance à un en-tête
 * {@code Host} arbitraire.
 */
@ConfigurationProperties("kex.a2a.server")
public record A2aServerProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("Argos Supervisor") String agentName,
        @DefaultValue("Agent de supervision et diagnostic Kafka gouverné par Argos Supervisor") String agentDescription,
        @DefaultValue("http://localhost:8081") String publicBaseUrl,
        @DefaultValue("65536") int maxRequestBytes,
        @DefaultValue("200") int maxTasksPerTenant,
        @DefaultValue Set<String> readOnlyTools,
        @DefaultValue("15m") Duration taskTimeout) {

    @ConstructorBinding
    public A2aServerProperties {
        agentName = (agentName == null || agentName.isBlank()) ? "Argos Supervisor" : agentName.trim();
        agentDescription = agentDescription == null ? "" : agentDescription.trim();
        publicBaseUrl = (publicBaseUrl == null || publicBaseUrl.isBlank())
                ? "http://localhost:8081" : publicBaseUrl.trim().replaceAll("/+$", "");
        readOnlyTools = readOnlyTools == null ? Set.of() : Set.copyOf(readOnlyTools);
        // Au-delà, une tâche encore active est réputée interrompue : son exécution a disparu avec
        // une réplique arrêtée ou un client parti, et rien d'autre ne la terminerait.
        taskTimeout = taskTimeout == null ? Duration.ofMinutes(15) : taskTimeout;
        if (taskTimeout.isZero() || taskTimeout.isNegative()) {
            throw new IllegalArgumentException("kex.a2a.server.task-timeout doit être positif");
        }
        if (maxRequestBytes < 1024 || maxRequestBytes > 1_048_576) {
            throw new IllegalArgumentException("kex.a2a.server.max-request-bytes doit être compris entre 1024 et 1048576");
        }
        if (maxTasksPerTenant < 1 || maxTasksPerTenant > 10_000) {
            throw new IllegalArgumentException("kex.a2a.server.max-tasks-per-tenant doit être compris entre 1 et 10000");
        }
    }

    /** Mêmes réglages, délai de tâche par défaut (15 min). */
    public A2aServerProperties(boolean enabled, String agentName, String agentDescription, String publicBaseUrl,
                               int maxRequestBytes, int maxTasksPerTenant, Set<String> readOnlyTools) {
        this(enabled, agentName, agentDescription, publicBaseUrl, maxRequestBytes, maxTasksPerTenant, readOnlyTools,
                Duration.ofMinutes(15));
    }

    public static A2aServerProperties enabledAt(String publicBaseUrl) {
        return new A2aServerProperties(true, "Argos Supervisor",
                "Agent de supervision et diagnostic Kafka gouverné par Argos Supervisor",
                publicBaseUrl, 65_536, 200, Set.of());
    }
}
