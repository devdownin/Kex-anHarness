// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Une proposition de configuration de la supervision, tirée d'un manifeste en vigueur. Une par
 * couple (composant, commit). Chaque transition est gardée dans {@code history}, avec son acteur :
 * c'est elle qui permet de vérifier, après coup, que l'approbateur n'est pas l'exécutant.
 *
 * @param owner      le propriétaire déclaré du composant ({@code spec.owner} du catalog-info),
 *                   tel que le manifeste le porte ; {@code null} s'il n'en déclare pas
 * @param snapshotId l'instantané d'architecture d'où la proposition a été tirée
 * @param revision   incrémentée à chaque transition : deux validations concurrentes ne passent pas
 *                   toutes les deux
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SupervisionProposal(
        String id,
        String componentId,
        String commit,
        String contentHash,
        String owner,
        String snapshotId,
        ProposalContent content,
        ProposalState state,
        long revision,
        Instant proposedAt,
        String approvedBy,
        List<Transition> history) {

    /** Une transition franchie. */
    public record Transition(ProposalState from, ProposalState to, String actor, Instant at, String reason) {
    }

    SupervisionProposal moved(ProposalState to, String actor, Instant at, String reason) {
        List<Transition> next = new ArrayList<>(history);
        next.add(new Transition(state, to, actor, at, reason));
        return new SupervisionProposal(id, componentId, commit, contentHash, owner, snapshotId, content, to,
                revision + 1, proposedAt, to == ProposalState.APPROVED ? actor : approvedBy, List.copyOf(next));
    }
}
