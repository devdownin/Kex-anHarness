// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

public class ProposalNotFoundException extends RuntimeException {

    public ProposalNotFoundException(String id) {
        super("Proposition inconnue : " + id);
    }
}
