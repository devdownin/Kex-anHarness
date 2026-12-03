// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;

/** Une transition de la machine à états, horodatée par le harnais, et pourquoi. */
public record InvestigationEvent(InvestigationState from, InvestigationState to, Instant at, String reason) {

    public InvestigationEvent {
        if (to == null || at == null) throw new IllegalArgumentException("Une transition dit vers quoi et quand");
    }
}
