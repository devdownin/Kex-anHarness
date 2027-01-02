// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.concurrent.atomic.AtomicLong;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Compteurs d'observabilité des garde-fous d'autonomie (suivi Palier 3) : blocages
 * {@link ForbiddenActionGuard}, {@link ActionPreconditions}, {@link ActionCadenceGuard},
 * retours arrière automatiques ({@code N0}/{@code N1}) ou escaladés ({@code N2}+), et
 * rétrogradations d'autonomie.
 */
public final class SupervisionGuardrailMetrics {

    public record Snapshot(long forbiddenBlocked, long preconditionBlocked, long cadenceBlocked,
                           long autoRollbacks, long escalatedRollbacks, long autonomyDowngrades) {
        public static final Snapshot EMPTY = new Snapshot(0, 0, 0, 0, 0, 0);
    }

    private final AtomicLong forbiddenBlocked = new AtomicLong();
    private final AtomicLong preconditionBlocked = new AtomicLong();
    private final AtomicLong cadenceBlocked = new AtomicLong();
    private final AtomicLong autoRollbacks = new AtomicLong();
    private final AtomicLong escalatedRollbacks = new AtomicLong();
    private final AtomicLong autonomyDowngrades = new AtomicLong();

    private final Counter forbiddenCounter;
    private final Counter preconditionCounter;
    private final Counter cadenceCounter;
    private final Counter autoRollbackCounter;
    private final Counter escalatedRollbackCounter;
    private final Counter downgradeCounter;

    public SupervisionGuardrailMetrics() {
        this(null);
    }

    public SupervisionGuardrailMetrics(MeterRegistry meters) {
        if (meters == null) {
            this.forbiddenCounter = null;
            this.preconditionCounter = null;
            this.cadenceCounter = null;
            this.autoRollbackCounter = null;
            this.escalatedRollbackCounter = null;
            this.downgradeCounter = null;
        }
        else {
            this.forbiddenCounter = Counter.builder("kex.supervision.guardrail.blocked")
                    .tag("reason", "forbidden")
                    .description("Actions bloquées par ForbiddenActionGuard")
                    .register(meters);
            this.preconditionCounter = Counter.builder("kex.supervision.guardrail.blocked")
                    .tag("reason", "precondition")
                    .description("Actions bloquées par ActionPreconditions")
                    .register(meters);
            this.cadenceCounter = Counter.builder("kex.supervision.guardrail.blocked")
                    .tag("reason", "cadence")
                    .description("Actions bloquées par ActionCadenceGuard")
                    .register(meters);
            this.autoRollbackCounter = Counter.builder("kex.supervision.rollback")
                    .tag("mode", "auto")
                    .description("Retours arrière exécutés automatiquement (N0/N1)")
                    .register(meters);
            this.escalatedRollbackCounter = Counter.builder("kex.supervision.rollback")
                    .tag("mode", "escalated")
                    .description("Retours arrière escaladés à validation humaine (N2+)")
                    .register(meters);
            this.downgradeCounter = Counter.builder("kex.supervision.autonomy.downgrades")
                    .description("Rétrogradations automatiques d'autonomie par couple (processus, capacité)")
                    .register(meters);
        }
    }

    public void recordForbiddenBlocked() {
        forbiddenBlocked.incrementAndGet();
        if (forbiddenCounter != null) {
            forbiddenCounter.increment();
        }
    }

    public void recordPreconditionBlocked() {
        preconditionBlocked.incrementAndGet();
        if (preconditionCounter != null) {
            preconditionCounter.increment();
        }
    }

    public void recordCadenceBlocked() {
        cadenceBlocked.incrementAndGet();
        if (cadenceCounter != null) {
            cadenceCounter.increment();
        }
    }

    public void recordAutoRollback() {
        autoRollbacks.incrementAndGet();
        if (autoRollbackCounter != null) {
            autoRollbackCounter.increment();
        }
    }

    public void recordEscalatedRollback() {
        escalatedRollbacks.incrementAndGet();
        if (escalatedRollbackCounter != null) {
            escalatedRollbackCounter.increment();
        }
    }

    public void recordAutonomyDowngrade() {
        autonomyDowngrades.incrementAndGet();
        if (downgradeCounter != null) {
            downgradeCounter.increment();
        }
    }

    public Snapshot snapshot() {
        return new Snapshot(
                forbiddenBlocked.get(),
                preconditionBlocked.get(),
                cadenceBlocked.get(),
                autoRollbacks.get(),
                escalatedRollbacks.get(),
                autonomyDowngrades.get());
    }
}
