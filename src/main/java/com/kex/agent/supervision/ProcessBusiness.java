// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;

/**
 * Le contexte métier déclaré d'un processus, tel que la vue d'ensemble le sert.
 *
 * @param deadlineAt l'échéance du jour, dans son fuseau, en instant absolu : la console en tire
 *                   « il reste » ou « dépassée » avec sa propre horloge, sans recalculer de fuseau.
 *                   {@code null} sans échéance déclarée
 */
public record ProcessBusiness(String processId, String name, Criticality criticality, String impact,
                              String deadline, String zone, Instant deadlineAt) {
}
