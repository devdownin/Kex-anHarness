// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/kafka-reading.js', 'utf8');
const { readingFacts, topicMissing } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

// Un outil multi-topics : seule la ligne du topic ouvert est montrée.
const activity = { topics: [
  { topic: 'autre', verdict: 'ACTIVE' },
  { topic: 'orders', verdict: 'SILENT', messages: { measured: false, reason: 'partition 2 illisible' }, lastOffset: null,
    partitions: [0, 1], window: { from: 'a', to: 'b' } },
] };
const facts = readingFacts(activity, 'orders');
assert.deepEqual(facts.map((item) => item.label), ['topic', 'verdict', 'messages', 'lastOffset', 'partitions', 'window · from', 'window · to']);
assert.deepEqual(facts[2], { label: 'messages', kind: 'measured', measured: false, value: null, reason: 'partition 2 illisible' });
// Un champ nul est dit absent, pas omis ni changé en zéro.
assert.deepEqual(facts[3], { label: 'lastOffset', kind: 'absent' });
assert.equal(facts[4].value, '0, 1');

// La ligne d'un autre topic n'est jamais prise pour celle-ci.
assert.deepEqual(readingFacts({ topics: [{ topic: 'autre' }] }, 'orders'), []);
assert.equal(topicMissing({ topics: [{ topic: 'autre' }] }, 'orders'), true);
assert.equal(topicMissing({ queueTopic: 'dlt' }, 'orders'), false);

// Une charge utile simple se lit telle quelle ; une liste longue se compte.
const dlq = readingFacts({ queueTopic: 'orders.dlt', signatures: [{ a: 1 }, { a: 2 }], trend: { slope: { measured: true, value: 3 } } });
assert.deepEqual(dlq.map((item) => [item.label, item.kind]), [['queueTopic', 'value'], ['signatures', 'count'], ['trend · slope', 'measured']]);
assert.deepEqual(readingFacts(null), []);
console.log('✓ lectures Kafka : ligne du seul topic ouvert, champ nul dit absent, mesure absente jamais zéro');
