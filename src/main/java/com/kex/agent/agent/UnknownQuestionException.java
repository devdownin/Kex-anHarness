// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

/** La question à reprendre n'est plus dans la mémoire de l'agent : expirée, résumée ou jamais reçue. */
public class UnknownQuestionException extends RuntimeException {
    public UnknownQuestionException() {
        super("L'agent n'a plus cette question en mémoire : elle a expiré ou a été résumée. "
                + "Reprenez depuis une question plus récente, ou posez-la dans une nouvelle conversation.");
    }
}
