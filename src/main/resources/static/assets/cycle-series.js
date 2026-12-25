// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Ce que disent les derniers cycles, sans DOM : l'alignement des processus sur les mêmes colonnes et
// la phrase qui double chaque dessin. Un cycle sans relevé garde sa colonne, vide.

const WORDS = { OK: 'OK', WARNING: 'attention', ERROR: 'erreur', UNKNOWN: 'inconnu' };

/** Une case par cycle, dans l'ordre de `history.cycles` ; `state: null` = ce cycle n'a rien relevé ici. */
export function processCells(history, processId) {
  const series = (history?.processes || []).find((item) => item.processId === processId);
  const byCycle = new Map((series?.points || []).map((point) => [point.cycleId, point]));
  return (history?.cycles || []).map((cycle) => {
    const point = byCycle.get(cycle.id);
    return { at: point?.at || cycle.at, state: point?.state || null, delayMillis: point?.delayMillis ?? null,
      failed: Boolean(cycle.failure) };
  });
}

/** Depuis combien de relevés consécutifs le dernier état dure ; un cycle sans relevé rompt la suite. */
export function currentRun(cells) {
  const state = cells.at(-1)?.state;
  if (!state) return null;
  let length = 0;
  while (length < cells.length && cells[cells.length - 1 - length].state === state) length += 1;
  return { state, length, since: cells[cells.length - length].at };
}

/** La grille dite en une phrase, pour qui ne la voit pas. */
export function describeCells(cells, clock) {
  const counts = Object.keys(WORDS).map((state) => [cells.filter((cell) => cell.state === state).length, WORDS[state]]);
  const missing = cells.filter((cell) => !cell.state).length;
  const parts = [...counts, [missing, 'sans relevé']].filter(([count]) => count).map(([count, word]) => `${count} ${word}`);
  const run = currentRun(cells);
  return `${cells.length} dernier${cells.length > 1 ? 's' : ''} cycle${cells.length > 1 ? 's' : ''} : ${parts.join(', ')}`
    + (run && run.state !== 'OK' ? ` ; ${WORDS[run.state]} depuis ${clock(run.since)}` : '');
}
