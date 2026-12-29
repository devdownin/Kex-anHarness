// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

/** Le suivi a changé depuis que l'opérateur l'a lu : la demande est valide, c'est l'état qui la refuse. */
public class AlertFollowUpConflictException extends RuntimeException {

    public AlertFollowUpConflictException(String message) {
        super(message);
    }
}
