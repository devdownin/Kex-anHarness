// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// La lecture d'une proposition ARGOS, sans DOM : quel état montrer, quels gestes offrir. Le serveur
// reste seul juge (qui approuve, qui exécute) ; ce module évite seulement d'offrir un geste qu'il
// refuserait à coup sûr pour l'état affiché.

export const PROPOSAL_LABELS = {
  PROPOSED: 'À valider',
  APPROVED: 'Approuvée — en attente d’application',
  REJECTED: 'Refusée',
  SUPERSEDED: 'Remplacée par un commit plus récent',
  APPLYING: 'Application en cours',
  APPLIED: 'Appliquée — vérification en attente',
  VERIFIED: 'Vérifiée dans Explorer',
  FAILED: 'En échec',
};

const PROPOSAL_TAGS = {
  PROPOSED: 'PENDING', APPROVED: 'PENDING', APPLYING: 'RUNNING', APPLIED: 'RUNNING',
  VERIFIED: 'OK', FAILED: 'ERROR', REJECTED: 'UNKNOWN', SUPERSEDED: 'UNKNOWN',
};

export const proposalTag = (state) => PROPOSAL_TAGS[state] || 'UNKNOWN';

export const DRIFT_LABELS = {
  CONFORM: 'Conforme',
  DRIFTED: 'Dérive',
  // Un Explorer illisible ne prouve pas l'absence de dérive : l'inconnu se dit comme tel.
  UNKNOWN: 'Inconnu — Explorer illisible',
};

const DRIFT_TAGS = { CONFORM: 'OK', DRIFTED: 'WARNING', UNKNOWN: 'UNKNOWN' };

export const driftTag = (status) => DRIFT_TAGS[status] || 'UNKNOWN';

/** Les filtres de la liste : ce qui attend quelqu'un, ce qui est en vigueur, tout. */
export const PROPOSAL_FILTERS = {
  ACTION: ['PROPOSED', 'APPROVED', 'FAILED', 'APPLYING', 'APPLIED'],
  CURRENT: ['VERIFIED'],
  ALL: null,
};

export function matchesFilter(proposal, filter) {
  const states = PROPOSAL_FILTERS[filter];
  return !states || states.includes(proposal.state);
}

/**
 * Les gestes que l'état permet. {@code sync} : la réconciliation vers Explorer est montée ; sans
 * elle, une proposition approuvée n'a rien à appliquer d'ici.
 */
export function proposalActions(proposal, sync) {
  const actions = [];
  if (proposal.state === 'PROPOSED') actions.push('approve', 'reject');
  if (sync && ['APPROVED', 'FAILED', 'APPLYING', 'APPLIED'].includes(proposal.state)) actions.push('apply');
  if (sync && !['REJECTED', 'SUPERSEDED'].includes(proposal.state)) actions.push('plan');
  return actions;
}

export function applyLabel(state) {
  if (state === 'FAILED') return 'Reprendre l’application';
  if (state === 'APPLYING' || state === 'APPLIED') return 'Reprendre et vérifier';
  return 'Appliquer à Explorer';
}

/** Le dernier motif inscrit : pourquoi elle est dans cet état. */
export function lastReason(proposal) {
  const history = proposal.history || [];
  return history.length ? history[history.length - 1].reason || '' : '';
}

/** Les ENF qui ne seront pas mesurées par Explorer, quelle qu'en soit la raison. */
export function unsupervisedCount(proposal) {
  return (proposal.content?.unsupervised || []).length;
}
