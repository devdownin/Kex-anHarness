// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Suivi de qualification et rétrogradation automatique d'autonomie par couple
 * {@code (processId, capability)}.
 *
 * <p>Aligne la gouvernance sur le passage Palier 2 → Palier 3 : l'autonomie ne s'accorde jamais
 * à l'agent entier mais par couple mesuré (par défaut : au moins {@value #DEFAULT_MIN_EXECUTIONS}
 * exécutions vérifiées et {@value #DEFAULT_MIN_SUCCESS_RATE} de taux de succès), avec
 * <b>rétrogradation automatique immédiate</b> dès le premier échec vérifié
 * ({@link DecisionStatus#VERIFICATION_FAILED} ou {@link DecisionStatus#FAILED}) jusqu'à
 * requalification humaine explicite.
 */
public final class AutonomyQualificationTracker {

    public static final int DEFAULT_MIN_EXECUTIONS = 30;
    public static final double DEFAULT_MIN_SUCCESS_RATE = 0.95;

    public record Key(String processId, Capability capability) { }

    public record Snapshot(int verifiedCount, int failedCount, boolean downgraded,
                           String downgradedReason, Instant updatedAt) {
        public int total() {
            return verifiedCount + failedCount;
        }

        public double successRate() {
            int t = total();
            return t == 0 ? 0.0 : (double) verifiedCount / t;
        }
    }

    private final int minVerifiedExecutions;
    private final double minSuccessRate;
    private final Map<Key, Snapshot> records = new ConcurrentHashMap<>();

    public AutonomyQualificationTracker() {
        this(DEFAULT_MIN_EXECUTIONS, DEFAULT_MIN_SUCCESS_RATE);
    }

    public AutonomyQualificationTracker(int minVerifiedExecutions, double minSuccessRate) {
        if (minVerifiedExecutions < 1 || !(minSuccessRate > 0.0 && minSuccessRate <= 1.0)) {
            throw new IllegalArgumentException("Seuils de qualification invalides");
        }
        this.minVerifiedExecutions = minVerifiedExecutions;
        this.minSuccessRate = minSuccessRate;
    }

    /**
     * Enregistre le verdict final d'une exécution. Retourne {@code true} si cet enregistrement
     * vient de déclencher une rétrogradation automatique.
     */
    public boolean recordOutcome(String processId, Capability capability, DecisionStatus status, Instant at) {
        if (processId == null || processId.isBlank() || capability == null || status == null) {
            return false;
        }
        if (status != DecisionStatus.VERIFIED && status != DecisionStatus.VERIFICATION_FAILED
                && status != DecisionStatus.FAILED) {
            return false;
        }
        Key key = new Key(processId, capability);
        boolean[] newlyDowngraded = {false};
        records.compute(key, (k, previous) -> {
            int verified = previous == null ? 0 : previous.verifiedCount();
            int failed = previous == null ? 0 : previous.failedCount();
            boolean wasDowngraded = previous != null && previous.downgraded();
            String reason = previous == null ? null : previous.downgradedReason();

            if (status == DecisionStatus.VERIFIED) {
                verified++;
            }
            else {
                failed++;
                if (!wasDowngraded) {
                    newlyDowngraded[0] = true;
                }
                reason = "Rétrogradation automatique après " + status + " le " + at;
                return new Snapshot(verified, failed, true, reason, at);
            }
            int total = verified + failed;
            boolean belowBar = total >= minVerifiedExecutions && ((double) verified / total) < minSuccessRate;
            if (belowBar && !wasDowngraded) {
                newlyDowngraded[0] = true;
                reason = "Taux de succès vérifié sous le seuil " + minSuccessRate;
            }
            return new Snapshot(verified, failed, wasDowngraded || belowBar, reason, at);
        });
        return newlyDowngraded[0];
    }

    /** Vrai si ce couple a subi un échec vérifié et exige désormais une validation humaine. */
    public boolean isDowngraded(String processId, Capability capability) {
        if (processId == null || capability == null) {
            return false;
        }
        Snapshot snap = records.get(new Key(processId, capability));
        return snap != null && snap.downgraded();
    }

    /** Vrai si le couple a franchi le seuil Palier 2 → 3 sans rétrogradation active. */
    public boolean isQualifiedForAutomatic(String processId, Capability capability) {
        if (processId == null || capability == null) {
            return false;
        }
        Snapshot snap = records.get(new Key(processId, capability));
        return snap != null && !snap.downgraded()
                && snap.total() >= minVerifiedExecutions
                && snap.successRate() >= minSuccessRate;
    }

    public Snapshot snapshot(String processId, Capability capability) {
        if (processId == null || capability == null) {
            return new Snapshot(0, 0, false, null, null);
        }
        return records.getOrDefault(new Key(processId, capability), new Snapshot(0, 0, false, null, null));
    }

    /** Requalification humaine explicite : remet à zéro le drapeau de rétrogradation et les compteurs. */
    public void requalify(String processId, Capability capability, Instant at) {
        if (processId == null || capability == null) {
            return;
        }
        records.put(new Key(processId, capability), new Snapshot(0, 0, false, null, at));
    }

    /** Hydrate l'état depuis la persistance au démarrage (profil {@code shared-memory}). */
    public void loadAll(Map<Key, Snapshot> initial) {
        if (initial == null || initial.isEmpty()) {
            return;
        }
        initial.forEach((key, value) -> {
            if (key != null && value != null) {
                records.put(key, value);
            }
        });
    }

    /** Vue d'un couple précis, qu'il ait déjà été exercé ou non. */
    public AutonomyQualification qualification(String processId, Capability capability) {
        Snapshot snap = snapshot(processId, capability);
        return toView(new Key(processId, capability), snap);
    }

    /** Tous les couples suivis, triés de façon déterministe par processus puis capacité. */
    public java.util.List<AutonomyQualification> all() {
        return records.entrySet().stream()
                .sorted(java.util.Comparator
                        .comparing((Map.Entry<Key, Snapshot> e) -> e.getKey().processId())
                        .thenComparing(e -> e.getKey().capability().name()))
                .map(entry -> toView(entry.getKey(), entry.getValue()))
                .toList();
    }

    private AutonomyQualification toView(Key key, Snapshot snap) {
        boolean qualified = !snap.downgraded()
                && snap.total() >= minVerifiedExecutions
                && snap.successRate() >= minSuccessRate;
        return new AutonomyQualification(key.processId(), key.capability(),
                snap.verifiedCount(), snap.failedCount(),
                minVerifiedExecutions, minSuccessRate,
                snap.successRate(), qualified, snap.downgraded(),
                snap.downgradedReason(), snap.updatedAt());
    }
}
