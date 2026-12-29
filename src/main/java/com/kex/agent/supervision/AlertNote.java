// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;

/**
 * Une ligne du suivi humain d'une alerte. Jamais modifiée ni retirée : la relève lit ce qui a été
 * dit, dans l'ordre où cela l'a été.
 *
 * @param recipient à qui le relais est proposé, {@code null} s'il est laissé à l'équipe ou si la ligne
 *                  n'est pas un relais. Une proposition, pas une affectation : l'alerte n'a personne
 *                  tant que quelqu'un ne l'a pas prise
 */
public record AlertNote(Instant at, String actor, Kind kind, String recipient, String text) {

    public enum Kind {
        TAKEN, NOTE, HANDOVER
    }
}
