// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const load = async (name) => import('data:text/javascript;base64,'
  + Buffer.from(await readFile(`src/main/resources/static/assets/${name}`, 'utf8')).toString('base64'));
const { usageLabels } = await load('answer-usage.js');
const { turnsBefore } = await load('conversation-branch.js');
const texts = (...args) => usageLabels(...args).map((label) => label.text.replace(/[\u202f\u00a0]/g, ' '));

assert.deepEqual(usageLabels(null), []);
// Un fournisseur qui ne rend que des totaux garde l'affichage d'avant.
assert.deepEqual(texts({ inputTokens: 900, outputTokens: 40 }), ['900 entrée · 40 sortie jetons']);
assert.deepEqual(texts({ inputTokens: 44000, outputTokens: 20, contextTokens: 24000, promptTokens: 44000, cachedTokens: 22000 }, 128000),
  ['44 000 entrée · 20 sortie jetons', 'contexte : 24 000 sur 128 000 jetons (19 %)', 'cache : 50 % relus']);
// Zéro mesuré n'est pas « non communiqué ».
assert.deepEqual(texts({ contextTokens: 500, promptTokens: 500, cachedTokens: 0 }), ['contexte : 500 jetons', 'cache : 0 % relus']);
assert.deepEqual(texts({ contextTokens: 500, promptTokens: 500, cachedTokens: null }), ['contexte : 500 jetons', 'cache : non communiqué']);
assert.equal(usageLabels({ contextTokens: 7000 }, 8192)[0].alert, true);
assert.equal(usageLabels({ contextTokens: 1000 }, 8192)[0].alert, false);

const turns = ['Topics ?', 'orders', 'Retard ?', '12', 'Retard ?', '15']
  .map((text, index) => ({ role: index % 2 ? 'agent' : 'user', text }));
assert.equal(turnsBefore(turns, 'Retard ?').length, 4);
assert.equal(turnsBefore(turns, 'Retard ?', 2).length, 2);
// Un essai en échec est à l'écran mais pas dans la transcription.
assert.equal(turnsBefore(turns, 'Retard ?', 3).length, 2);
assert.deepEqual(turnsBefore(turns, 'Topics ?'), []);
assert.deepEqual(turnsBefore(turns, '12'), []);
console.log('Jetons, contexte, cache et reprise : OK');
