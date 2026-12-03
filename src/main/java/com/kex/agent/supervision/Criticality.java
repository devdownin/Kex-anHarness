// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

/**
 * Ce que coûte au métier l'arrêt d'un processus, déclaré par un humain. L'agent ne la devine pas :
 * un processus sans criticité déclarée ne passe ni devant ni derrière sur une supposition.
 */
public enum Criticality {
    CRITICAL, HIGH, MEDIUM, LOW
}
