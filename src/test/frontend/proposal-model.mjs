// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/proposal-model.js', 'utf8');
const model = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

const p = (state, history = []) => ({ state, history, content: { unsupervised: ['NFR-CPU-01'] } });

// Trancher n'existe que pour une proposition à valider ; appliquer n'existe qu'avec la réconciliation.
assert.deepEqual(model.proposalActions(p('PROPOSED'), false), ['approve', 'reject']);
assert.deepEqual(model.proposalActions(p('PROPOSED'), true), ['approve', 'reject', 'plan']);
assert.deepEqual(model.proposalActions(p('APPROVED'), false), []);
assert.deepEqual(model.proposalActions(p('APPROVED'), true), ['apply', 'plan']);
assert.deepEqual(model.proposalActions(p('FAILED'), true), ['apply', 'plan']);
assert.deepEqual(model.proposalActions(p('VERIFIED'), true), ['plan']);
assert.deepEqual(model.proposalActions(p('SUPERSEDED'), true), []);
assert.deepEqual(model.proposalActions(p('REJECTED'), true), []);

assert.equal(model.applyLabel('FAILED'), 'Reprendre l’application');
assert.equal(model.applyLabel('APPLYING'), 'Reprendre et vérifier');
assert.equal(model.applyLabel('APPROVED'), 'Appliquer à Explorer');

// Un état inconnu n'est jamais montré comme bon.
assert.equal(model.proposalTag('VERIFIED'), 'OK');
assert.equal(model.proposalTag('FAILED'), 'ERROR');
assert.equal(model.proposalTag('NOUVEAU'), 'UNKNOWN');
assert.equal(model.driftTag('UNKNOWN'), 'UNKNOWN');
assert.equal(model.driftTag('DRIFTED'), 'WARNING');
assert.match(model.DRIFT_LABELS.UNKNOWN, /illisible/);

assert.ok(model.matchesFilter(p('FAILED'), 'ACTION'));
assert.ok(!model.matchesFilter(p('VERIFIED'), 'ACTION'));
assert.ok(model.matchesFilter(p('VERIFIED'), 'CURRENT'));
assert.ok(model.matchesFilter(p('REJECTED'), 'ALL'));

assert.equal(model.lastReason(p('FAILED', [{ reason: 'a' }, { reason: 'Explorer indisponible' }])), 'Explorer indisponible');
assert.equal(model.lastReason(p('PROPOSED')), '');
assert.equal(model.unsupervisedCount(p('PROPOSED')), 1);

// Une exigence sans mesure n'est ni tenue ni à zéro.
assert.equal(model.requirementTag('CONFORM'), 'OK');
assert.equal(model.requirementTag('BREACHED'), 'WARNING');
for (const status of ['INCONCLUSIVE', 'UNKNOWN', 'UNSUPPORTED', 'NOUVEAU']) assert.equal(model.requirementTag(status), 'UNKNOWN');
const reading = { unit: 'ms', comparator: 'lte', threshold: 500, value: 620.4 };
assert.equal(model.requirementLine(reading), '620,4 ms, attendu ≤ 500 ms');
assert.equal(model.requirementLine({ ...reading, value: null }), 'non mesurée, attendu ≤ 500 ms');
assert.equal(model.requirementLine({ unit: 'ratio', comparator: 'gte', threshold: 0.99, value: 0 }), '0, attendu ≥ 0,99');
assert.deepEqual(model.byUrgency([{ status: 'CONFORM' }, { status: 'UNKNOWN' }, { status: 'BREACHED' }]).map((r) => r.status),
  ['BREACHED', 'UNKNOWN', 'CONFORM']);
console.log('✓ proposal-model');
