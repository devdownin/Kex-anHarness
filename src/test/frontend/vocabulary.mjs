// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/vocabulary.js', 'utf8');
const { coverageSentence, formatScore, stopReasonLabel, callStatusLabel, clusterVerdict, catchUpVerdict, measured } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

// Une couverture complète ne dit rien ; une enveloppe absente ne prétend ni l'un ni l'autre.
assert.equal(coverageSentence({ complete: true, stopReason: 'EXHAUSTED' }), null);
assert.equal(coverageSentence(null), null);
assert.equal(coverageSentence({ complete: false, stopReason: 'NOT_REPORTED' }).tone, 'unknown');
// « Relevé partiel (EXHAUSTED) » se contredisait : la contradiction est nommée, jamais l'enum brut.
const contradictory = coverageSentence({ complete: false, stopReason: 'EXHAUSTED', detail: 'deux topics sans compte' });
assert.match(contradictory.text, /contradictoire/);
assert.match(contradictory.text, /deux topics sans compte/);
assert.doesNotMatch(contradictory.text, /EXHAUSTED/);
const partial = coverageSentence({ complete: false, stopReason: 'TIME_BUDGET', notReached: ['a', 'b'] });
assert.match(partial.text, /budget de temps épuisé/);
assert.match(partial.text, /Non lu : a, b/);
assert.equal(stopReasonLabel('TOPIC_LIMIT'), 'plafond de topics atteint');
assert.equal(stopReasonLabel('NEW_REASON'), 'NEW_REASON', 'une valeur inconnue reste lisible');

// Un score sous le seuil ne s'affiche jamais égal au seuil.
assert.equal(formatScore(0.8499, 0.85), '0.849');
assert.equal(formatScore(0.84999, 0.85), '0.849');
assert.equal(formatScore(0.85, 0.85), '0.85');
assert.equal(formatScore(0.9, 0.85), '0.90');
assert.equal(formatScore(0.42, 0.85), '0.42');
assert.equal(formatScore(0.42), '0.42');
assert.equal(formatScore(null, 0.85), null, 'un score absent n’est pas zéro');

assert.equal(callStatusLabel('SUCCESS'), 'Réussi');
assert.equal(callStatusLabel('REFUSED'), 'Refusé');
assert.equal(callStatusLabel(undefined), 'statut non rendu');
assert.deepEqual(clusterVerdict('DEGRADED'), ['WARNING', 'Cluster dégradé']);
assert.deepEqual(clusterVerdict(undefined), ['UNKNOWN', 'Verdict non rendu']);
assert.deepEqual(catchUpVerdict('NOT_CATCHING_UP'), ['ERROR', 'Ne rattrape pas']);

// Une mesure absente est nulle avec sa raison, jamais zéro.
assert.deepEqual(measured({ measured: false, reason: 'premier relevé' }), { value: null, reason: 'premier relevé' });
assert.deepEqual(measured({ measured: true, value: 0 }), { value: 0, reason: null });
assert.deepEqual(measured(undefined), { value: null, reason: 'aucune mesure rendue' });
console.log('✓ vocabulaire : couverture contradictoire nommée, score jamais arrondi au seuil, mesure absente jamais zéro');
const { changeKindLabel } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));
assert.equal(changeKindLabel('OFFSETS_MOVED_BACK'), 'offsets reculés (réinitialisation)');
assert.equal(changeKindLabel('NEW_KIND'), 'NEW_KIND');
