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
}
