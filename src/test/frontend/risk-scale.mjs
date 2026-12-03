// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/risk-scale.js', 'utf8');
const { toolRisk, riskLabel, needsConfirmation, RISK_LEVELS } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

assert.deepEqual(Object.keys(RISK_LEVELS), ['N0', 'N1', 'N2', 'N3']);
assert.equal(toolRisk({ name: 'kex_list_topics', annotations: { readOnlyHint: true } }).level, 'N0');
assert.equal(toolRisk({ name: 'x', readOnlyByPolicy: true }).level, 'N0');
// Destructif l'emporte sur une lecture seule déclarée : le pire des deux est retenu.
assert.equal(toolRisk({ name: 'purge_topic', annotations: { readOnlyHint: true } }).level, 'N3');
assert.equal(toolRisk({ name: 'restart_consumer' }).level, 'N2');
assert.equal(toolRisk({ name: 'x', annotations: { readOnlyHint: false } }).level, 'N2');
// N1 ne se déduit jamais d'une annotation.
assert.ok(!['N1'].includes(toolRisk({ name: 'set_log_level', annotations: { idempotentHint: true } }).level));
// Sans déclaration : aucun niveau prêté, signalé non classé, pas de confirmation imposée.
const unknown = toolRisk({ name: 'describe' });
assert.deepEqual([unknown.level, unknown.classified], [null, false]);
assert.equal(riskLabel(null, false), 'Non classé');
assert.equal(needsConfirmation(null), false);
assert.equal(riskLabel('N2'), 'N2 · Modéré');
assert.equal(riskLabel(null), 'Niveau non déclaré');
assert.equal(riskLabel('N9'), 'N9 · niveau inconnu');
assert.equal(needsConfirmation('N0'), false);
assert.equal(needsConfirmation('N1'), true);
console.log('✓ échelle N0–N3 : N1 jamais déduit, non classé sans niveau prêté, non déclaré jamais deviné');
