// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Instant;
import java.util.List;

/**
 * Résultat consolidé d'une mission multi-agents (MCP + A2A) avec provenance, couverture et
 * distinction explicite des états dégradés ({@code PARTIAL}, {@code UNKNOWN}, {@code NEEDS_INPUT}).
 */
public record A2aMissionResult(
        String missionId,
        String correlationId,
        String objective,
        A2aMissionPlan.Mode mode,
        Verdict verdict,
        boolean coverageComplete,
        List<BranchOutcome> outcomes,
        String summary,
        List<String> warnings,
        Instant startedAt,
        Instant finishedAt) {

    public enum Verdict { COMPLETE, PARTIAL, NEEDS_INPUT, FAILED, UNKNOWN }

    public enum BranchStatus { COMPLETE, PARTIAL, NEEDS_INPUT, UNAVAILABLE, DENIED, ERROR }

    public A2aMissionResult {
        outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    public record BranchOutcome(
            String stepId,
            A2aMissionPlan.StepKind kind,
            String target,
            String operation,
            BranchStatus status,
            String untrustedContent,
            String evidenceHash,
            Instant observedAt,
            long durationMillis,
            String delegationId,
            String detail) {
    }
}
