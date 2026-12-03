// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Décompte des investigations pour le Centre d'opérations, sans DOM : testé sous Node
// (src/test/frontend/investigation-summary.mjs).

// Ordre de la machine à états (InvestigationState) : le décompte se lit dans le sens du parcours.
export const STATE_ORDER = [
  'INGESTED', 'TRIAGED', 'HYPOTHESIZING', 'INVESTIGATING', 'EVALUATING', 'DIAGNOSED', 'CONFIRMING',
  'AWAITING_APPROVAL', 'REMEDIATING', 'VERIFYING', 'VERIFICATION_FAILED', 'ESCALATED', 'CLOSED', 'CANCELLED',
];

// Une investigation attend un humain quand le moteur ne peut plus avancer seul : diagnostic à
// confirmer, action à approuver, vérification en échec ou escalade.
const AWAITING_HUMAN = new Set(['CONFIRMING', 'AWAITING_APPROVAL', 'VERIFICATION_FAILED', 'ESCALATED']);
const FINISHED = new Set(['CLOSED', 'CANCELLED']);

/**
 * Une investigation ouverte compte quelle que soit la période : rester ouverte deux jours ne la rend
 * pas moins ouverte. Seules les terminées sont bornées à la période du contexte opérateur, comme le
 * reste de l'écran. Un état inconnu de la console est compté à part, jamais rangé dans un autre.
 */
export function investigationCounts(rows, inPeriod = () => true) {
  const byState = new Map();
  let open = 0;
  let awaitingHuman = 0;
  let finished = 0;
  for (const row of rows || []) {
    const state = row?.state;
    if (FINISHED.has(state)) {
      if (!inPeriod(row.updated_at)) continue;
      finished += 1;
    } else {
      open += 1;
      if (AWAITING_HUMAN.has(state)) awaitingHuman += 1;
    }
    byState.set(state, (byState.get(state) || 0) + 1);
  }
  const known = STATE_ORDER.filter((state) => byState.has(state)).map((state) => [state, byState.get(state)]);
  const unknown = [...byState].filter(([state]) => !STATE_ORDER.includes(state));
  return { open, awaitingHuman, finished, states: [...known, ...unknown] };
}
