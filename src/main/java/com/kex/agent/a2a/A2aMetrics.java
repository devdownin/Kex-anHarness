// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * Métriques Micrometer dédiées au protocole A2A v1.0.1 (client, serveur, missions).
 *
 * <p>Étiquettes à faible cardinalité uniquement ({@code operation}, {@code outcome}, {@code mode},
 * {@code verdict}) : jamais d'identifiant de tâche ou de conversation dans les tags Prometheus.
 */
public final class A2aMetrics {

    private final MeterRegistry registry;
    private final AtomicLong clientCalls = new AtomicLong();
    private final AtomicLong clientErrors = new AtomicLong();
    private final AtomicLong serverRequests = new AtomicLong();
    private final AtomicLong serverErrors = new AtomicLong();
    private final AtomicLong missionsExecuted = new AtomicLong();
    private final AtomicLong missionsComplete = new AtomicLong();

    public A2aMetrics(MeterRegistry registry) {
        this.registry = registry != null ? registry : new SimpleMeterRegistry();
    }

    public static A2aMetrics noop() {
        return new A2aMetrics(new SimpleMeterRegistry());
    }

    public void recordClientCall(String operation, String outcome, long durationMillis) {
        String op = normalize(operation);
        String out = normalize(outcome);
        clientCalls.incrementAndGet();
        if (!"ok".equals(out)) clientErrors.incrementAndGet();
        Counter.builder("kex.a2a.client.calls")
                .description("Nombre d'appels sortants du client A2A v1.0.1")
                .tag("operation", op)
                .tag("outcome", out)
                .register(registry)
                .increment();
        Timer.builder("kex.a2a.client.duration")
                .description("Durée des appels sortants du client A2A v1.0.1")
                .tag("operation", op)
                .tag("outcome", out)
                .register(registry)
                .record(Duration.ofMillis(Math.max(0, durationMillis)));
    }

    public void recordServerRequest(String method, String outcome, long durationMillis) {
        String m = normalize(method);
        String out = normalize(outcome);
        serverRequests.incrementAndGet();
        if (!"ok".equals(out)) serverErrors.incrementAndGet();
        Counter.builder("kex.a2a.server.requests")
                .description("Nombre de requêtes entrantes du serveur A2A v1.0.1")
                .tag("method", m)
                .tag("outcome", out)
                .register(registry)
                .increment();
        Timer.builder("kex.a2a.server.duration")
                .description("Durée de traitement des requêtes du serveur A2A v1.0.1")
                .tag("method", m)
                .tag("outcome", out)
                .register(registry)
                .record(Duration.ofMillis(Math.max(0, durationMillis)));
    }

    public void recordMission(A2aMissionPlan.Mode mode, A2aMissionResult.Verdict verdict, long durationMillis) {
        String modeTag = mode == null ? "unknown" : mode.name().toLowerCase();
        String verdictTag = verdict == null ? "unknown" : verdict.name().toLowerCase();
        missionsExecuted.incrementAndGet();
        if (verdict == A2aMissionResult.Verdict.COMPLETE) missionsComplete.incrementAndGet();
        Counter.builder("kex.a2a.missions.executed")
                .description("Nombre de missions multi-agents (MCP + A2A) exécutées")
                .tag("mode", modeTag)
                .tag("verdict", verdictTag)
                .register(registry)
                .increment();
        Timer.builder("kex.a2a.missions.duration")
                .description("Durée d'exécution des missions multi-agents (MCP + A2A)")
                .tag("mode", modeTag)
                .tag("verdict", verdictTag)
                .register(registry)
                .record(Duration.ofMillis(Math.max(0, durationMillis)));
    }

    public Snapshot snapshot() {
        return new Snapshot(
                clientCalls.get(),
                clientErrors.get(),
                serverRequests.get(),
                serverErrors.get(),
                missionsExecuted.get(),
                missionsComplete.get());
    }

    private static String normalize(String value) {
        return (value == null || value.isBlank()) ? "unknown" : value.trim().toLowerCase();
    }

    public record Snapshot(
            long clientCalls,
            long clientErrors,
            long serverRequests,
            long serverErrors,
            long missionsExecuted,
            long missionsComplete) {
    }
}
