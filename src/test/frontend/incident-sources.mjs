// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/incident-sources.js', 'utf8');
const { declaredOwners, deploymentLane } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

// Sans source déclarée, aucune piste n'est dessinée : une piste vide dirait « rien n'a été déployé ».
const unconfigured = deploymentLane({ tool: 'kex_deployment_events', data: { status: 'NOT_CONFIGURED', events: [] },
  coverage: { stopReason: 'PARTIAL_FAILURE' } });
assert.equal(unconfigured.lane, null);
assert.match(unconfigured.note, /aucune source déclarée/);
assert.match(unconfigured.note, /explorer\.mcp\.deployments\.topic/);

const missing = deploymentLane({ data: { status: 'SOURCE_MISSING', source: 'ops.deployments', events: [] } });
assert.equal(missing.lane, null);
assert.match(missing.note, /ops\.deployments n’existe pas/);

assert.equal(deploymentLane({ unavailable: 'serveur injoignable' }).lane, null);
assert.match(deploymentLane({ unavailable: 'serveur injoignable' }).note, /serveur injoignable/);

// Lus : une marque par déploiement, l'échec en erreur, l'heure de publication nommée comme telle.
const read = deploymentLane({
  data: { status: 'READ', source: 'ops.deployments', events: [
    { at: '2026-12-04T09:15:00Z', service: 'billing', version: '2.4.0', status: 'SUCCEEDED', actor: 'ci-bot', timeSource: 'PAYLOAD' },
    { at: '2026-12-04T09:20:00Z', service: 'billing', version: '2.4.1', status: 'FAILED', timeSource: 'RECORD' },
  ] },
  coverage: { stopReason: 'EXHAUSTED' },
});
assert.equal(read.lane.label, 'Déploiements');
assert.deepEqual(read.lane.events.map((event) => [event.label, event.state]), [['billing 2.4.0', 'OK'], ['billing 2.4.1', 'ERROR']]);
assert.match(read.lane.events[0].detail, /par ci-bot/);
assert.match(read.lane.events[1].detail, /heure de publication/);
assert.match(read.note, /pas une cause/);

// Une liste vide ne prouve l'absence que si la lecture est allée au bout.
assert.match(deploymentLane({ data: { status: 'READ', events: [] }, coverage: { stopReason: 'EXHAUSTED' } }).note,
  /Aucun déploiement publié/);
assert.match(deploymentLane({ data: { status: 'READ', events: [] }, coverage: { stopReason: 'RECORD_LIMIT' } }).note,
  /l’absence n’est pas prouvée/);

// Propriétaires : ceux que la topologie déclare autour du topic, jamais un responsable inventé.
const topology = { services: [
  { service: 'checkout', owner: 'team-paiement', produces: ['demo.orders'], consumes: [] },
  { service: 'billing', owner: null, produces: [], consumes: ['demo.orders'] },
  { service: 'shipping', owner: 'team-logistique', produces: [], consumes: ['demo.shipments'] },
] };
const owned = declaredOwners(topology, 'demo.orders');
assert.deepEqual(owned.owners, [
  { service: 'checkout', owner: 'team-paiement', roles: ['produit'] },
  { service: 'billing', owner: null, roles: ['consomme'] },
]);
assert.match(owned.note, /1 service\(s\) sans équipe déclarée/);
assert.match(declaredOwners({ services: [topology.services[0]] }, 'demo.orders').note, /pas un responsable affecté/);
assert.deepEqual(declaredOwners(topology, 'demo.unknown').owners, []);
assert.match(declaredOwners(topology, 'demo.unknown').note, /Aucun service déclaré/);
assert.match(declaredOwners({ disabled: true }, 'demo.orders').note, /Topologie non déclarée/);
assert.deepEqual(declaredOwners(topology, ''), { owners: [], note: '' });

console.log('incident-sources : ok');
