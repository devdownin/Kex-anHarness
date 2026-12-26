// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Les comptes derrière les dessins de l'agent, sans DOM : la frise d'activité, le devenir des
// décisions, l'erreur du modèle de prévision face aux méthodes simples.

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
/** Au-delà de deux jours, une barre par heure ne se lit plus : la frise passe au jour. */
const HOURLY_SPAN = 2 * DAY;
const MAX_BUCKETS = 60;

const LANES = [['ALERT', 'Alertes'], ['DECISION', 'Décisions'], ['OPERATOR', 'Opérateurs'], ['AGENT', 'Agent et système']];

/** Le geste d'audit appartient à une décision, à un humain, ou à l'agent lui-même. */
export function auditLane(row) {
  if (row.decisionId) return 'DECISION';
  return ['agent', 'système', 'system'].includes(String(row.actor || '').toLowerCase()) ? 'AGENT' : 'OPERATOR';
}

function floorTo(at, size) {
  const date = new Date(at);
  if (size === DAY) date.setHours(0, 0, 0, 0);
  else date.setMinutes(0, 0, 0);
  return date.getTime();
}

function next(at, size) {
  const date = new Date(at);
  // Par le calendrier, pas par addition : un jour de changement d'heure n'a pas 24 heures.
  if (size === DAY) date.setDate(date.getDate() + 1);
  else date.setTime(at + HOUR);
  return date.getTime();
}

/**
 * Un rang par type, une case par heure (ou par jour). La frise commence au plus ancien événement lu :
 * avant lui rien n'a été relevé, et une case vide y passerait pour une heure calme.
 */
export function activityLanes(events, now = Date.now()) {
  const dated = events.map((event) => ({ ...event, time: new Date(event.at).getTime() }))
    .filter((event) => Number.isFinite(event.time) && event.time <= now);
  if (!dated.length) return null;
  const oldest = dated.reduce((least, event) => Math.min(least, event.time), now);
  const size = now - oldest > HOURLY_SPAN ? DAY : HOUR;
  const starts = [];
  for (let at = floorTo(oldest, size); at <= now; at = next(at, size)) starts.push(at);
  const kept = starts.slice(-MAX_BUCKETS);
  const lanes = LANES.map(([id, label]) => ({ id, label, total: 0, failed: 0, cells: kept.map((at) => ({ at, count: 0, failed: 0 })) }));
  for (const event of dated) {
    const lane = lanes.find((item) => item.id === event.lane);
    if (!lane || event.time < kept[0]) continue;
    let index = kept.length - 1;
    while (kept[index] > event.time) index -= 1;
    lane.total += 1;
    lane.cells[index].count += 1;
    if (event.state === 'ERROR') { lane.failed += 1; lane.cells[index].failed += 1; }
  }
  return { unit: size === DAY ? 'jour' : 'heure', from: kept[0], truncated: kept.length < starts.length, lanes,
    max: Math.max(1, ...lanes.flatMap((lane) => lane.cells.map((cell) => cell.count))) };
}

const OUTCOMES = {
  VERIFIED: ['confirmed', 'Résultat confirmé', 'OK'],
  EXECUTED: ['unverified', 'Exécutées, non vérifiées', 'UNKNOWN'],
  EXECUTED_UNVERIFIED: ['unverified', 'Exécutées, non vérifiées', 'UNKNOWN'],
  VERIFICATION_UNKNOWN: ['unverified', 'Exécutées, non vérifiées', 'UNKNOWN'],
  VERIFICATION_FAILED: ['missed', 'Objectif non atteint', 'ERROR'],
  FAILED: ['failed', 'En échec', 'ERROR'],
  SIMULATED: ['simulated', 'Simulées', 'WARNING'],
  BLOCKED: ['blocked', 'Bloquées', 'WARNING'],
};
const OUTCOME_ORDER = ['confirmed', 'unverified', 'simulated', 'blocked', 'missed', 'failed'];
const ROUTE_ORDER = ['human', 'agent', 'unsigned', 'pending', 'advice', 'rejected', 'expired'];

function route(decision) {
  const { status, resolvedBy } = decision;
  if (status === 'PENDING_APPROVAL') return ['pending', 'En attente', 'PENDING'];
  if (status === 'REJECTED') return ['rejected', 'Refusées', 'UNKNOWN'];
  if (status === 'EXPIRED') return ['expired', 'Expirées sans réponse', 'WARNING'];
  const signed = String(resolvedBy || '').toLowerCase();
  const human = signed && !['agent', 'système', 'system'].includes(signed);
  // Bloquée d'emblée, la proposition reste un conseil ; bloquée après un accord humain, c'est une issue.
  if (status === 'BLOCKED' && !human) return ['advice', 'Recommandation seule', 'WARNING'];
  if (human) return ['human', 'Approuvées par un humain', 'PENDING'];
  if (signed) return ['agent', 'Exécutées seules', 'PENDING'];
  return ['unsigned', 'Sans auteur consigné', 'UNKNOWN'];
}

/**
 * Chaque décision suit un seul chemin : les largeurs s'additionnent donc exactement, ce que les
 * compteurs de `/performance`, qui se recoupent, ne garantissent pas.
 */
export function decisionFlow(decisions) {
  if (!decisions?.length) return null;
  const routes = new Map();
  const outcomes = new Map();
  const links = new Map();
  const add = (map, [id, label, state]) => map.set(id, { id, label, state, count: (map.get(id)?.count || 0) + 1 });
  for (const decision of decisions) {
    const way = route(decision);
    add(routes, way);
    if (!['human', 'agent', 'unsigned'].includes(way[0])) continue;
    const outcome = OUTCOMES[decision.status] || ['other', decision.status || 'Issue non communiquée', 'UNKNOWN'];
    add(outcomes, outcome);
    const key = `${way[0]}>${outcome[0]}`;
    links.set(key, { from: way[0], to: outcome[0], count: (links.get(key)?.count || 0) + 1 });
  }
  const sorted = (map, order) => [...map.values()].sort((a, b) => (order.indexOf(a.id) + 99) % 99 - (order.indexOf(b.id) + 99) % 99);
  return { total: decisions.length, routes: sorted(routes, ROUTE_ORDER), outcomes: sorted(outcomes, OUTCOME_ORDER), links: [...links.values()] };
}

/** L'erreur moyenne du modèle et des méthodes simples, la plus faible d'abord ; `null` = non mesurée. */
export function modelErrors(quality, labels = {}) {
  const value = (score) => (typeof score === 'number' && Number.isFinite(score) ? score : null);
  const model = value(quality?.timesfmMetrics?.mae);
  const rows = [{ id: 'TIMESFM', label: 'TimesFM', mae: model, model: true },
    ...Object.entries(quality?.baselineMae || {}).map(([id, score]) => ({ id, label: labels[id] || id, mae: value(score), model: false }))]
    .sort((a, b) => (a.mae ?? Infinity) - (b.mae ?? Infinity) || Number(b.model) - Number(a.model));
  const simple = rows.filter((row) => !row.model && row.mae !== null);
  if (model === null || !simple.length) return { rows, best: null, verdict: null };
  const best = simple[0];
  const verdict = model < best.mae ? 'BETTER' : model > best.mae ? 'WORSE' : 'EQUAL';
  return { rows, best, verdict };
}
