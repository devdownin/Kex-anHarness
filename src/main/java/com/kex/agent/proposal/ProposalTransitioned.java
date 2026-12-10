// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

/**
 * Publié après chaque transition enregistrée d'une proposition. Les indicateurs s'y abonnent plutôt
 * que d'être appelés par le domaine, comme l'architecture s'abonne aux manifestes.
 */
public record ProposalTransitioned(SupervisionProposal proposal, SupervisionProposal.Transition transition) {
}
