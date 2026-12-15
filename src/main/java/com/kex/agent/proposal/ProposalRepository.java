// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.util.List;
import java.util.Optional;

/**
 * Les propositions, persistées : c'est ce qui permet de reprendre après un redémarrage là où la
 * machine à états s'était arrêtée. Fichiers par défaut (instance unique), base sous {@code shared-memory}.
 */
public interface ProposalRepository {

    /** {@code false} si l'identifiant existe déjà. */
    boolean create(SupervisionProposal proposal);

    Optional<SupervisionProposal> find(String id);

    List<SupervisionProposal> list();

    /** Remplace si la révision stockée est encore {@code expectedRevision} ; sinon {@code false}. */
    boolean replace(SupervisionProposal proposal, long expectedRevision);
}
