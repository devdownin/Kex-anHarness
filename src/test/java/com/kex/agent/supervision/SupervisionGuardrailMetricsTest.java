// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SupervisionGuardrailMetricsTest {

    @Test
    void enregistreTousLesCompteursEtMetriquesMicrometer() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SupervisionGuardrailMetrics metrics = new SupervisionGuardrailMetrics(registry);

        metrics.recordForbiddenBlocked();
        metrics.recordPreconditionBlocked();
        metrics.recordPreconditionBlocked();
        metrics.recordCadenceBlocked();
        metrics.recordAutoRollback();
        metrics.recordEscalatedRollback();
        metrics.recordAutonomyDowngrade();

        SupervisionGuardrailMetrics.Snapshot snap = metrics.snapshot();
        assertThat(snap.forbiddenBlocked()).isEqualTo(1);
        assertThat(snap.preconditionBlocked()).isEqualTo(2);
        assertThat(snap.cadenceBlocked()).isEqualTo(1);
        assertThat(snap.autoRollbacks()).isEqualTo(1);
        assertThat(snap.escalatedRollbacks()).isEqualTo(1);
        assertThat(snap.autonomyDowngrades()).isEqualTo(1);

        assertThat(registry.get("kex.supervision.guardrail.blocked").tag("reason", "forbidden").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("kex.supervision.guardrail.blocked").tag("reason", "precondition").counter().count())
                .isEqualTo(2.0);
        assertThat(registry.get("kex.supervision.guardrail.blocked").tag("reason", "cadence").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("kex.supervision.rollback").tag("mode", "auto").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("kex.supervision.rollback").tag("mode", "escalated").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("kex.supervision.autonomy.downgrades").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void fonctionneSansRegistreMicrometer() {
        SupervisionGuardrailMetrics metrics = new SupervisionGuardrailMetrics();
        metrics.recordForbiddenBlocked();
        metrics.recordPreconditionBlocked();
        metrics.recordCadenceBlocked();
        metrics.recordAutoRollback();
        metrics.recordEscalatedRollback();
        metrics.recordAutonomyDowngrade();

        assertThat(metrics.snapshot()).isEqualTo(new SupervisionGuardrailMetrics.Snapshot(1, 1, 1, 1, 1, 1));
    }
}
