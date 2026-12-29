// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/kafka-names.js', 'utf8');
const { groupRows, splitNames } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

const topics = ['orders', 'orders.dlt', 'orders-v2', 'billing', 'ab'].map((name) => ({ name }));
const groups = groupRows({
  orders: { groups: [{ groupId: 'billing', verdict: 'CAUGHT_UP' }, { groupId: 'relance', verdict: 'BEHIND' }] },
  'orders-v2': { groups: [{ groupId: 'billing', verdict: 'STALLED' }] },
  illisible: null,
});
assert.deepEqual(groups.map((row) => `${row.group}/${row.topic}`), ['billing/orders-v2', 'relance/orders', 'billing/orders']);

const links = (text) => splitNames(text, { topics, groups }).filter((part) => part.topic)
  .map((part) => (part.group ? `${part.group}@${part.topic}+${part.others}` : part.topic));

// Le nom le plus long gagne ; le point d'une fin de phrase n'est pas dans le nom.
assert.deepEqual(links('Rejets dans orders.dlt, rien dans orders.'), ['orders.dlt', 'orders']);
// Un nom approchant n'est jamais rapproché.
assert.deepEqual(links('preorders, orders_old, orders.new et Orders'), []);
assert.deepEqual(links('ab'), []);
// Même nom pour un topic et un groupe : c'est la phrase qui tranche.
assert.deepEqual(links('Le topic billing'), ['billing']);
// Le topic cité l'emporte sur le plus en retard.
assert.deepEqual(links('Le groupe « billing » n’avance plus'), ['billing@orders-v2+1']);
assert.deepEqual(links('groupe billing sur orders'), ['billing@orders+1', 'orders']);
assert.deepEqual(links('relance en retard'), ['relance@orders+0']);
// Le texte est rendu tel quel, morceau par morceau.
const text = 'relance lit orders, puis s’arrête.';
assert.equal(splitNames(text, { topics, groups }).map((part) => part.text).join(''), text);
assert.deepEqual(splitNames(text), [{ text }]);
console.log('✓ noms Kafka : nom entier seulement, groupe distingué du topic, texte intact');
