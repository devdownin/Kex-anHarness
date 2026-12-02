// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

/** Le locataire a atteint son plafond de tâches actives : on refuse la nouvelle plutôt que d'oublier une en cours. */
public class A2aServerBusyException extends RuntimeException {
    public A2aServerBusyException(String message) {
        super(message);
    }
}
