// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Les comptes derrière la frise d'activité, le devenir des décisions et l'erreur de prévision.
import assert from 'node:assert/strict';
import { activityLanes, auditLane, decisionFlow, modelErrors } from '../../main/resources/static/assets/agent-figures.js';

// ── Frise d'activité ────────────────────────────────────────────────────
const now = new Date(2026, 11, 25, 12, 30).getTime();
const ago = (minutes) => new Date(now - minutes * 60_000).toISOString();
assert.equal(auditLane({ actor: 'Agent' }), 'AGENT');
assert.equal(auditLane({ actor: 'Système' }), 'AGENT');
assert.equal(auditLane({ actor: 'lea' }), 'OPERATOR');
assert.equal(auditLane({ actor: 'lea', decisionId: 'd1' }), 'DECISION', 'le verdict d’un humain appartient à la décision');

assert.equal(activityLanes([], now), null);
assert.equal(activityLanes([{ at: 'illisible', lane: 'ALERT' }], now), null);
const hours = activityLanes([
  { at: ago(5), lane: 'ALERT', state: 'ERROR' }, { at: ago(10), lane: 'ALERT', state: 'WARNING' },
  { at: ago(95), lane: 'OPERATOR', state: 'OK' },
], now);
assert.equal(hours.unit, 'heure');
assert.equal(hours.lanes[0].cells.length, 3, 'la frise commence au plus ancien événement lu, pas avant');
assert.deepEqual(hours.lanes[0].cells.map((cell) => cell.count), [0, 0, 2]);
assert.equal(hours.lanes[0].failed, 1);
assert.equal(hours.max, 2, 'une seule échelle pour tous les rangs');
assert.equal(hours.lanes.find((lane) => lane.id === 'OPERATOR').cells[0].count, 1);
const days = activityLanes([{ at: ago(5 * 24 * 60), lane: 'AGENT', state: 'OK' }, { at: ago(1), lane: 'AGENT', state: 'OK' }], now);
assert.equal(days.unit, 'jour');
assert.equal(days.lanes[3].cells.length, 6);
const long = activityLanes([{ at: ago(200 * 24 * 60), lane: 'AGENT', state: 'OK' }, { at: ago(1), lane: 'AGENT', state: 'OK' }], now);
assert.equal(long.truncated, true);
assert.equal(long.lanes[3].total, 1, 'un événement hors de la frise n’est pas compté dans son rang');

// ── Devenir des décisions ───────────────────────────────────────────────
assert.equal(decisionFlow([]), null);
assert.equal(decisionFlow(null), null);
const decision = (status, resolvedBy = null) => ({ status, resolvedBy });
const flow = decisionFlow([decision('VERIFIED', 'lea'), decision('FAILED', 'lea'), decision('EXECUTED_UNVERIFIED', 'Agent'),
  decision('PENDING_APPROVAL'), decision('REJECTED', 'lea'), decision('EXPIRED', 'Système'), decision('BLOCKED', 'Agent'),
  decision('BLOCKED', 'lea'), decision('SIMULATED')]);
const count = (nodes) => Object.fromEntries(nodes.map((node) => [node.id, node.count]));
assert.deepEqual(count(flow.routes), { human: 3, agent: 1, unsigned: 1, pending: 1, advice: 1, rejected: 1, expired: 1 });
assert.deepEqual(count(flow.outcomes), { confirmed: 1, unverified: 1, simulated: 1, blocked: 1, failed: 1 });
const sum = (nodes) => nodes.reduce((total, node) => total + node.count, 0);
assert.equal(sum(flow.routes), flow.total, 'chaque décision suit un seul chemin');
assert.equal(sum(flow.links), sum(flow.outcomes));
assert.equal(decisionFlow([decision('ETAT_NOUVEAU', 'lea')]).outcomes[0].label, 'ETAT_NOUVEAU', 'un état inconnu s’affiche, il ne disparaît pas');

// ── Erreur du modèle ────────────────────────────────────────────────────
const quality = (mae, baselineMae) => ({ timesfmMetrics: { mae }, baselineMae });
const better = modelErrors(quality(125, { LAST_VALUE: 200, SEASONAL_NAIVE: 150 }), { SEASONAL_NAIVE: 'Saisonnalité naïve' });
assert.deepEqual(better.rows.map((row) => row.id), ['TIMESFM', 'SEASONAL_NAIVE', 'LAST_VALUE']);
assert.equal(better.verdict, 'BETTER');
assert.equal(better.best.label, 'Saisonnalité naïve');
assert.equal(modelErrors(quality(180, { LAST_VALUE: 150 })).verdict, 'WORSE');
assert.equal(modelErrors(quality(150, { LAST_VALUE: 150 })).verdict, 'EQUAL');
const unmeasured = modelErrors(quality(null, { LAST_VALUE: 150 }));
assert.equal(unmeasured.verdict, null, 'une erreur non mesurée n’est pas une erreur nulle');
assert.equal(unmeasured.rows.at(-1).id, 'TIMESFM');
assert.equal(modelErrors(quality(10, { LAST_VALUE: null })).verdict, null);

console.log('✓ Frise d’activité, devenir des décisions, erreur de prévision');
