// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/cycle-series.js', 'utf8');
const { currentRun, describeCells, processCells } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

const cycle = (id, extra = {}) => ({ id, at: `t${id}`, measured: true, failure: null, ...extra });
const point = (cycleId, state, delayMillis) => ({ cycleId, at: `t${cycleId}`, state, delayMillis });
const history = {
  cycles: [cycle(1), cycle(2, { measured: false, failure: 'fournisseur injoignable' }), cycle(3), cycle(4)],
  processes: [
    { processId: 'orders', points: [point(1, 'OK', 0), point(3, 'ERROR', 90000), point(4, 'ERROR', null)] },
    { processId: 'late', points: [point(4, 'OK', 10)] },
  ],
};

// Le cycle en échec garde sa colonne : les processus restent alignés, et rien n'y est inventé.
const orders = processCells(history, 'orders');
assert.deepEqual(orders.map((cell) => cell.state), ['OK', null, 'ERROR', 'ERROR']);
assert.deepEqual(orders.map((cell) => cell.delayMillis), [0, null, 90000, null], 'un retard nul reste nul, un retard absent reste absent');
assert.equal(orders[1].failed, true);
assert.deepEqual(processCells(history, 'late').map((cell) => cell.state), [null, null, null, 'OK']);
assert.deepEqual(processCells(history, 'inconnu').map((cell) => cell.state), [null, null, null, null]);
assert.deepEqual(processCells(null, 'orders'), []);

const clock = (at) => at;
assert.deepEqual(currentRun(orders), { state: 'ERROR', length: 2, since: 't3' });
assert.equal(currentRun(processCells(history, 'inconnu')), null);
assert.equal(describeCells(orders, clock), '4 derniers cycles : 1 OK, 2 erreur, 1 sans relevé ; erreur depuis t3');
assert.equal(describeCells(processCells(history, 'late'), clock), '4 derniers cycles : 1 OK, 3 sans relevé');
console.log('✓ cycle series: alignement, cycles sans relevé, description');
