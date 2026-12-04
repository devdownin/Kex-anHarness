// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/flow-graph.js', 'utf8');
const { buildFlowGraph, layout, mergeOrigin, reach } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

const m = (value) => ({ value, measured: true });
const topology = { topics: ['orders', 'orders.validated'], services: [
  { service: 'checkout', produces: ['orders'], consumes: [], consumer_groups: [], depends_on: [] },
  { service: 'order-processor', owner: 'team-orders', produces: ['orders.validated'], consumes: ['orders'],
    consumer_groups: ['order-processor-group'], depends_on: ['pg-orders'] },
  { service: 'billing', produces: [], consumes: ['orders.validated', 'payments'], consumer_groups: ['billing-a', 'billing-b'], depends_on: [] },
] };
const observed = [{ name: 'orders', deadLetter: false, records: m(10) }, { name: 'orders.dlt', deadLetter: true }, { name: 'lonely' }];
const lags = {
  orders: { groups: [{ groupId: 'order-processor-group', verdict: 'CAUGHT_UP' }, { groupId: 'adhoc', verdict: 'BEHIND' }] },
  'orders.validated': { unavailable: 'injoignable' },
};
const graph = buildFlowGraph({ topology, observed, lags });
const byId = new Map(graph.nodes.map((node) => [node.id, node]));
const edge = (from, to) => graph.edges.find((item) => item.from === from && item.to === to);

// Déclaré et observé à la fois : l'origine dit les deux, jamais l'une à la place de l'autre.
assert.equal(edge('topic:orders', 'group:order-processor-group').origin, 'declared+observed');
assert.equal(byId.get('topic:orders').origin, 'declared+observed');
assert.equal(byId.get('topic:orders.validated').origin, 'declared', 'un topic déclaré absent du relevé reste déclaré seulement');
assert.equal(edge('topic:orders', 'group:adhoc').origin, 'observed');
assert.equal(byId.get('group:adhoc').verdict, 'BEHIND', 'le verdict est celui de l’outil');
// Une lecture indisponible n'invente aucun groupe.
assert.equal(graph.edges.filter((item) => item.from === 'topic:orders.validated' && item.to.startsWith('group:')).length, 0);
// Plusieurs groupes déclarés : on ne devine pas lequel lit quel topic.
assert.ok(edge('topic:orders.validated', 'consumer:billing'));
assert.equal(byId.get('group:billing-a'), undefined);
assert.ok(edge('consumer:order-processor', 'dependency:pg-orders'));
// Un topic relevé sans lien ni déclaration est compté, pas dessiné.
assert.deepEqual(graph.unlinkedTopics.sort(), ['lonely', 'orders.dlt']);
assert.equal(byId.get('topic:lonely'), undefined);

// Rayon d'impact : il traverse un service qui lit puis produit.
const scope = reach(graph, 'topic:orders');
assert.ok(scope.downstream.has('consumer:order-processor'));
assert.ok(scope.downstream.has('topic:orders.validated'), 'l’impact passe du consommateur au producteur du même service');
assert.ok(scope.upstream.has('producer:checkout'));

assert.deepEqual(layout(graph).map((column) => column.kind), ['producer', 'topic', 'group', 'consumer', 'dependency']);
assert.equal(mergeOrigin('declared', 'observed'), 'declared+observed');
assert.equal(mergeOrigin(undefined, 'observed'), 'observed');

// Sans topologie, seuls les liens observés existent.
const bare = buildFlowGraph({ topology: null, observed, lags });
assert.ok(bare.edges.every((item) => item.origin === 'observed'));
assert.deepEqual(buildFlowGraph().edges, []);
console.log('✓ carte des flux : origines fusionnées sans se substituer, aucun groupe deviné, rayon d’impact traversant');
