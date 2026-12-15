// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.nio.file.Path;

import com.fasterxml.jackson.databind.ObjectMapper;

/** Le dépôt de fichiers des propositions, pour les tests des domaines qui les appliquent. */
public final class ProposalRepositoryTestSupport {

    private ProposalRepositoryTestSupport() {
    }

    public static ProposalRepository files(ObjectMapper mapper, Path directory) {
        return new FileProposalRepository(mapper, directory);
    }
}
