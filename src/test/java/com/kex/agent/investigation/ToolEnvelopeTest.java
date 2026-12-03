// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.kex.agent.supervision.RiskLevel;
import com.kex.agent.supervision.StopReason;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolEnvelopeTest {
    private static final ToolEnvelope.Provenance PROVENANCE = new ToolEnvelope.Provenance("pg-orders-prod",
            Instant.parse("2026-12-03T08:12:04Z"), 42L, RiskLevel.N0, true, List.of(ToolEnvelope.ScrubbedBy.HARNESS));

    @Test
    void unResultatVideNEstUneAbsenceQueSiLeReleveEstEpuise() {
        var exhausted = new ToolEnvelope(ToolEnvelope.Status.SUCCESS, PROVENANCE,
                new ToolEnvelope.Coverage(StopReason.EXHAUSTED), List.of(), false);
        var budget = new ToolEnvelope(ToolEnvelope.Status.SUCCESS, PROVENANCE,
                new ToolEnvelope.Coverage(StopReason.TIME_BUDGET), List.of(), false);
        var silent = new ToolEnvelope(ToolEnvelope.Status.SUCCESS, PROVENANCE, null, List.of(), false);
        var failed = new ToolEnvelope(ToolEnvelope.Status.ERROR, PROVENANCE,
                new ToolEnvelope.Coverage(StopReason.EXHAUSTED), null, false);
        assertThat(exhausted.absenceIsConclusive()).isTrue();
        assertThat(budget.absenceIsConclusive()).isFalse();
        assertThat(silent.coverage().stopReason()).isEqualTo(StopReason.NOT_REPORTED);
        assertThat(silent.absenceIsConclusive()).isFalse();
        assertThat(failed.absenceIsConclusive()).isFalse();
        assertThat(new ToolEnvelope.Coverage(null)).isEqualTo(ToolEnvelope.Coverage.NOT_REPORTED);
    }

    @Test
    void scrubbedEtScrubbedByNePeuventPasSeContredire() {
        assertThatThrownBy(() -> new ToolEnvelope.Provenance("s", Instant.EPOCH, 1L, RiskLevel.N0, true, List.of()))
                .hasMessageContaining("même chose");
        assertThatThrownBy(() -> new ToolEnvelope.Provenance("s", Instant.EPOCH, 1L, RiskLevel.N0, false,
                List.of(ToolEnvelope.ScrubbedBy.SERVER))).hasMessageContaining("même chose");
        assertThat(new ToolEnvelope.Provenance("s", Instant.EPOCH, null, RiskLevel.N0, false, null).scrubbedBy()).isEmpty();
    }

    @Test
    void uneProvenanceEtUnStatutSontObligatoires() {
        assertThatThrownBy(() -> new ToolEnvelope.Provenance(" ", Instant.EPOCH, 1L, RiskLevel.N0, false, null))
                .hasMessageContaining("provenance");
        assertThatThrownBy(() -> new ToolEnvelope.Provenance("s", null, 1L, RiskLevel.N0, false, null))
                .hasMessageContaining("provenance");
        assertThatThrownBy(() -> new ToolEnvelope.Provenance("s", Instant.EPOCH, 1L, null, false, null))
                .hasMessageContaining("provenance");
        assertThatThrownBy(() -> new ToolEnvelope(null, PROVENANCE, null, null, false)).hasMessageContaining("statut");
        assertThatThrownBy(() -> new ToolEnvelope(ToolEnvelope.Status.SUCCESS, null, null, null, false))
                .hasMessageContaining("statut");
    }

    @Test
    void lEnveloppeDeLaFeuilleDeRouteSeLitTelleQuelle() throws Exception {
        String json = """
                {"status": "SUCCESS",
                 "provenance": {"source": "pg-orders-prod", "executed_at": "2026-12-03T08:12:04Z", "latency_ms": 42,
                                "risk_level": "N0", "scrubbed": true, "scrubbed_by": ["HARNESS"]},
                 "coverage": {"stop_reason": "EXHAUSTED"},
                 "data": {"active_connections": 100},
                 "truncation_applied": false}""";
        var envelope = new ObjectMapper().registerModule(new JavaTimeModule()).readValue(json, ToolEnvelope.class);
        assertThat(envelope.provenance().latencyMs()).isEqualTo(42L);
        assertThat(envelope.provenance().riskLevel()).isEqualTo(RiskLevel.N0);
        assertThat(envelope.absenceIsConclusive()).isTrue();
        assertThat(envelope.truncationApplied()).isFalse();
    }
}
