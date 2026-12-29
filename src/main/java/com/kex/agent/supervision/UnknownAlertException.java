// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

public class UnknownAlertException extends RuntimeException {

    public UnknownAlertException(String id) {
        super("Alerte inconnue ou sortie de l'historique : " + id);
    }
}
