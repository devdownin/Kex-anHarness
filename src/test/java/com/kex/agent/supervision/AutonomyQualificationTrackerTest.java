// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AutonomyQualificationTrackerTest {

    private static final Instant T0 = Instant.parse("2027-01-02T14:00:00Z");

    @Test
    void qualifie_un_couple_apres_seuil_verifie_et_retrograde_au_premier_echec() {
        AutonomyQualificationTracker tracker = new AutonomyQualificationTracker(3, 0.95);

        assertThat(tracker.isQualifiedForAutomatic("orders", Capability.RESTART_CONSUMER)).isFalse();
        assertThat(tracker.recordOutcome("orders", Capability.RESTART_CONSUMER, DecisionStatus.VERIFIED, T0)).isFalse();
        assertThat(tracker.recordOutcome("orders", Capability.RESTART_CONSUMER, DecisionStatus.VERIFIED, T0)).isFalse();
        assertThat(tracker.isQualifiedForAutomatic("orders", Capability.RESTART_CONSUMER)).isFalse();

        assertThat(tracker.recordOutcome("orders", Capability.RESTART_CONSUMER, DecisionStatus.VERIFIED, T0)).isFalse();
        assertThat(tracker.isQualifiedForAutomatic("orders", Capability.RESTART_CONSUMER)).isTrue();
        assertThat(tracker.isDowngraded("orders", Capability.RESTART_CONSUMER)).isFalse();

        // Un seul VERIFICATION_FAILED rétrograde immédiatement ce couple, sans toucher aux autres.
        assertThat(tracker.recordOutcome("orders", Capability.RESTART_CONSUMER, DecisionStatus.VERIFICATION_FAILED, T0)).isTrue();
        assertThat(tracker.isDowngraded("orders", Capability.RESTART_CONSUMER)).isTrue();
        assertThat(tracker.isQualifiedForAutomatic("orders", Capability.RESTART_CONSUMER)).isFalse();
        assertThat(tracker.isDowngraded("billing", Capability.RESTART_CONSUMER)).isFalse();

        // Requalification humaine explicite.
        tracker.requalify("orders", Capability.RESTART_CONSUMER, T0.plusSeconds(60));
        assertThat(tracker.isDowngraded("orders", Capability.RESTART_CONSUMER)).isFalse();
        assertThat(tracker.snapshot("orders", Capability.RESTART_CONSUMER).total()).isZero();
    }

    @Test
    void expose_la_vue_triee_et_hydrate_depuis_le_depot() {
        InMemorySupervisionStateRepository repo = new InMemorySupervisionStateRepository(50);
        AutonomyQualificationTracker.Key k1 = new AutonomyQualificationTracker.Key("orders", Capability.SCALE_CONSUMERS);
        AutonomyQualificationTracker.Key k2 = new AutonomyQualificationTracker.Key("billing", Capability.RESTART_CONSUMER);
        repo.storeQualification(k1, new AutonomyQualificationTracker.Snapshot(3, 0, false, null, T0));
        repo.storeQualification(k2, new AutonomyQualificationTracker.Snapshot(1, 1, true, "Échec vérifié", T0));

        AutonomyQualificationTracker hydrated = new AutonomyQualificationTracker(3, 0.95);
        hydrated.loadAll(repo.qualifications());

        assertThat(hydrated.all())
                .extracting(AutonomyQualification::processId, AutonomyQualification::qualified, AutonomyQualification::downgraded)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("billing", false, true),
                        org.assertj.core.groups.Tuple.tuple("orders", true, false));
        assertThat(hydrated.qualification("orders", Capability.SCALE_CONSUMERS).successRate()).isEqualTo(1.0);
    }
}
