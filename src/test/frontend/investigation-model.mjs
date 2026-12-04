// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/investigation-model.js', 'utf8');
const { evidenceMatrix, statePath } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

const at = (minute) => `2026-12-04T10:${String(minute).padStart(2, '0')}:00Z`;
const status = (steps) => Object.fromEntries(steps.map((step) => [step.state, step.status]));

// En cours de collecte : ce qui précède est franchi, la suite après le diagnostic reste inconnue.
const collecting = statePath([{ to: 'INGESTED', at: at(0) }, { to: 'TRIAGED', at: at(1) }, { to: 'HYPOTHESIZING', at: at(2) },
  { to: 'INVESTIGATING', at: at(3), reason: 'collecte' }], 'INVESTIGATING');
assert.deepEqual(collecting.map((step) => step.state),
  ['INGESTED', 'TRIAGED', 'HYPOTHESIZING', 'INVESTIGATING', 'EVALUATING', 'DIAGNOSED', 'BRANCH', 'CLOSED']);
assert.equal(status(collecting).INVESTIGATING, 'current');
assert.equal(status(collecting).TRIAGED, 'done');
assert.equal(status(collecting).BRANCH, 'upcoming', 'la branche n’est pas choisie avant le diagnostic');
assert.equal(collecting[3].reason, 'collecte');

// Une boucle évaluation → collecte se compte.
const looped = statePath([{ to: 'INVESTIGATING' }, { to: 'EVALUATING' }, { to: 'INVESTIGATING' }], 'INVESTIGATING');
assert.equal(looped.find((step) => step.state === 'INVESTIGATING').visits, 2);

// La branche suivie après le diagnostic est celle que les transitions montrent.
const approval = statePath([{ to: 'DIAGNOSED' }, { to: 'AWAITING_APPROVAL' }], 'AWAITING_APPROVAL');
assert.deepEqual(approval.slice(6).map((step) => step.state), ['AWAITING_APPROVAL', 'REMEDIATING', 'VERIFYING', 'CLOSED']);
assert.equal(status(statePath([{ to: 'DIAGNOSED' }, { to: 'CONFIRMING' }, { to: 'CLOSED' }], 'CLOSED')).CONFIRMING, 'done');

// Une sortie s'insère où le parcours a bifurqué ; la suite n'est pas atteinte.
const escalated = statePath([{ to: 'INGESTED' }, { to: 'TRIAGED' }, { to: 'HYPOTHESIZING' }, { to: 'INVESTIGATING' },
  { to: 'EVALUATING' }, { to: 'ESCALATED', at: at(9), reason: 'budget épuisé' }], 'ESCALATED');
assert.equal(escalated[5].state, 'ESCALATED');
assert.equal(escalated[5].status, 'exit');
assert.equal(escalated[5].reason, 'budget épuisé');
assert.equal(status(escalated).DIAGNOSED, 'skipped');

// Matrice : verdicts du registre, motif d'une preuve écartée, colonnes triées numériquement.
const hypotheses = [
  { hypothesis_id: 'H1', status: 'SUPPORTED', confidence_score: 0.8, supporting_evidence: [{ evidence_id: 'EV-10' }] },
  { hypothesis_id: 'H2', status: 'PROPOSED', confidence_score: null, supporting_evidence: [{ evidence_id: 'EV-2', tool: 't' }],
    refuting_evidence: [{ evidence_id: 'EV-3', tool: 't' }] },
];
const ledger = { confidence_threshold: 0.85, hypotheses: [{ hypothesis_id: 'H1', blockers: ['une source'], evidence: [
  { evidence_id: 'EV-10', role: 'supporting', counted: true }, { evidence_id: 'EV-9', role: 'refuting', counted: false, ignored_reason: 'hors fenêtre' }] }] };
const matrix = evidenceMatrix(hypotheses, ledger);
assert.deepEqual(matrix.columns, ['EV-2', 'EV-3', 'EV-9', 'EV-10']);
assert.equal(matrix.threshold, 0.85);
assert.deepEqual(matrix.rows[0].cells.get('EV-9'), { role: 'against', counted: false, reason: 'hors fenêtre', tool: undefined, arbitrated: true });
assert.equal(matrix.rows[0].cells.get('EV-10').counted, true);
// Sans entrée au registre, la citation est reprise mais non arbitrée — jamais « comptée ».
assert.equal(matrix.rows[1].cells.get('EV-3').role, 'against');
assert.equal(matrix.rows[1].cells.get('EV-3').counted, null);
assert.equal(matrix.rows[1].score, null, 'un score absent n’est pas zéro');
assert.equal(evidenceMatrix([], null).threshold, null);
console.log('✓ investigation : parcours tiré des transitions, sortie à sa place, matrice sans preuve comptée par défaut');
