// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;

/**
 * Vue exposée d'un couple {@code (processId, capability)} suivi par
 * {@link AutonomyQualificationTracker} (passage Palier 2 → Palier 3 et rétrogradation automatique).
 */
public record AutonomyQualification(String processId, Capability capability,
                                    int verifiedCount, int failedCount,
                                    int minVerifiedExecutions, double minSuccessRate,
                                    double successRate, boolean qualified, boolean downgraded,
                                    String downgradedReason, Instant updatedAt) {
}
