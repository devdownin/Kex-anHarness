// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * @param recipient à qui le relais est proposé, {@code null} pour le laisser à l'équipe
 * @param note      obligatoire : un relais sans consigne oblige la relève à tout refaire
 */
public record AlertHandoverRequest(@Size(max = 255) String recipient, @NotBlank @Size(max = 2000) String note) {
}
