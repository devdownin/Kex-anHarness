// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import jakarta.validation.constraints.Size;

/**
 * @param expectedOwner qui l'écran montrait comme responsable, {@code null} pour personne. S'il a
 *                      changé entre-temps, la prise est refusée : deux personnes ne doivent pas se
 *                      croire seules sur la même alerte
 */
public record AlertTakeRequest(@Size(max = 255) String expectedOwner, @Size(max = 2000) String note) {
}
