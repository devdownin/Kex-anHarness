// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

const source = await readFile('src/main/resources/static/assets/kafka-sql-assist-view.js', 'utf8');
const {
  DIALECTS, validationBadge, buildRequestPayload, formatRoutingSummary, formatTopicsContext,
} = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

assert.deepEqual(DIALECTS.map((d) => d.id), ['FLINK_SQL', 'KSQLDB', 'SQL']);

// Un statut VALID sans validated=true ne doit jamais s'afficher vert.
assert.deepEqual(validationBadge('VALID', true), { state: 'OK', label: 'Validée (lecture seule)' });
assert.deepEqual(validationBadge('VALID', false), { state: 'UNKNOWN', label: 'Validation non confirmée' });
assert.deepEqual(validationBadge('INVALID', false), { state: 'ERROR', label: 'Invalide selon le validateur' });
assert.deepEqual(validationBadge('UNAVAILABLE', false), { state: 'WARNING', label: 'Validation indisponible' });

assert.equal(buildRequestPayload({ question: '   ' }).ok, false);
assert.equal(buildRequestPayload({ question: 'x'.repeat(4001) }).ok, false);
assert.equal(buildRequestPayload({ question: 'SELECT 1', dialect: 'HIVE' }).ok, false);
assert.equal(buildRequestPayload({ question: 'SELECT 1', catalogContext: 'c'.repeat(12001) }).ok, false);

const minimal = buildRequestPayload({ question: '  Compter par statut  ', dialect: 'flink_sql', catalogContext: '   ' });
assert.equal(minimal.ok, true);
assert.deepEqual(minimal.payload, { question: 'Compter par statut', dialect: 'FLINK_SQL' });

const full = buildRequestPayload({
  question: 'Compter par fenêtre',
  dialect: 'KSQLDB',
  catalogContext: 'Table orders',
  conversationId: 'conv-42',
});
assert.equal(full.ok, true);
assert.deepEqual(full.payload, {
  question: 'Compter par fenêtre',
  dialect: 'KSQLDB',
  catalogContext: 'Table orders',
  conversationId: 'conv-42',
});

assert.equal(formatRoutingSummary(null), null);
assert.deepEqual(formatRoutingSummary({
  requestedTask: 'SQL',
  resolvedTask: 'SQL',
  endpoint: 'local-sql',
  provider: 'openai',
  model: 'gemma-4-e4b-it',
  fallbackUsed: true,
}), {
  label: 'SQL · local-sql · openai/gemma-4-e4b-it',
  fallback: true,
});

assert.equal(formatTopicsContext([]), '');
assert.equal(formatTopicsContext([{ name: 'orders' }, { name: 'payments' }]), 'Topics observés : orders, payments');
console.log('✓ assistant Flink SQL : validation honnête, garde-fous de charge utile, routage et topics');
