// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/investigation-summary.js', 'utf8');
const { investigationCounts } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

const old = '2026-01-01T00:00:00Z';
const recent = '2026-12-03T10:00:00Z';
const inPeriod = (iso) => iso === recent;
const rows = [
  { state: 'INVESTIGATING', updated_at: old },
  { state: 'CONFIRMING', updated_at: recent },
  { state: 'ESCALATED', updated_at: old },
  { state: 'CLOSED', updated_at: old },
  { state: 'CLOSED', updated_at: recent },
  { state: 'FUTUR_ETAT', updated_at: recent },
];
const counts = investigationCounts(rows, inPeriod);

// Une investigation ouverte compte hors période ; une close hors période ne compte pas.
assert.equal(counts.open, 4);
assert.equal(counts.finished, 1);
assert.equal(counts.awaitingHuman, 2);
// L'ordre suit la machine à états ; un état inconnu reste à part, à la fin, jamais reclassé.
assert.deepEqual(counts.states, [['INVESTIGATING', 1], ['CONFIRMING', 1], ['ESCALATED', 1], ['CLOSED', 1], ['FUTUR_ETAT', 1]]);
assert.deepEqual(investigationCounts([]), { open: 0, awaitingHuman: 0, finished: 0, states: [] });
assert.deepEqual(investigationCounts(null).states, []);
console.log('✓ investigations : ouvertes hors période, closes bornées, état inconnu jamais reclassé');
