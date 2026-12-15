// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

/** L'acteur n'a pas le droit de cette transition (D2 : ADMIN ou propriétaire ; jamais l'approbateur qui exécute). */
public class ProposalForbiddenException extends RuntimeException {

    public ProposalForbiddenException(String message) {
        super(message);
    }
}
