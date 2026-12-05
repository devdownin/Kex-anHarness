// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Rattrapage d'un groupe sur un topic : la question « billing aura-t-il rattrapé avant 18 h ? »
// dessinée. Deux outils de Kafka SQL Explorer, relayés sans recalcul : `kex_consumer_lag_trend`
// (le retard courant et le relevé complet précédent — deux points, pas une série) et
// `kex_catch_up_estimate` (l'instant projeté aux débits mesurés, ou pourquoi il n'y en a pas).
// Observé en trait plein, projection en pointillé ; une échéance saisie se lit contre la projection.
// Lu à l'ouverture seulement : chaque lecture est un appel MCP.

import { api, el, stateTag } from './core.js';
import { catchUpVerdict, measured } from './vocabulary.js';

const BASE = '/api/agent/kafka';
const NS = 'http://www.w3.org/2000/svg';
const W = 640;
const H = 200;
const PAD = { left: 56, right: 16, top: 14, bottom: 28 };
const CLOCK = new Intl.DateTimeFormat('fr-FR', { hour: '2-digit', minute: '2-digit' });
const NUMBER = new Intl.NumberFormat('fr-FR', { maximumFractionDigits: 2 });

function svg(tag, attributes = {}, text) {
  const node = document.createElementNS(NS, tag);
  Object.entries(attributes).forEach(([key, value]) => node.setAttribute(key, value));
  if (text !== undefined) node.textContent = text;
  return node;
}

function instant(value) {
  if (value === null || value === undefined) return null;
  const time = typeof value === 'number' ? value : Date.parse(value);
  return Number.isFinite(time) ? time : null;
}

/** Les points que les deux outils rendent réellement ; aucun n'est interpolé ni inventé. */
export function catchUpPoints(estimate, trend) {
  const observed = [];
  const previousAt = instant(measured(trend?.previousAtMs).value);
  const previousLag = measured(trend?.previousLag).value;
  if (previousAt !== null && previousLag !== null) observed.push({ at: previousAt, lag: Number(previousLag) });
  const currentLag = measured(trend?.currentLag).value;
  const currentAt = instant(trend?.measuredAtMs);
  if (currentAt !== null && currentLag !== null) observed.push({ at: currentAt, lag: Number(currentLag) });
  const backlog = measured(estimate?.backlogRecords).value;
  const backlogAt = instant(estimate?.windowEnd);
  if (backlogAt !== null && backlog !== null && !observed.some((point) => Math.abs(point.at - backlogAt) < 1000)) {
    observed.push({ at: backlogAt, lag: Number(backlog) });
  }
  observed.sort((left, right) => left.at - right.at);
  const eta = instant(measured(estimate?.estimatedCatchUpAt).value);
  const last = observed.at(-1);
  const projection = estimate?.verdict === 'CATCHING_UP' && eta !== null && last ? [last, { at: eta, lag: 0 }] : [];
  return { observed, projection, eta };
}

/** L'échéance « HH:MM » prise aujourd'hui, ou demain si l'heure est déjà passée. */
export function deadlineFrom(text, now = Date.now()) {
  const match = /^(\d{1,2}):(\d{2})$/.exec(text || '');
  if (!match) return null;
  const date = new Date(now);
  date.setHours(Number(match[1]), Number(match[2]), 0, 0);
  if (date.getTime() <= now) date.setDate(date.getDate() + 1);
  return date.getTime();
}

function chart({ observed, projection }, deadline) {
  const points = [...observed, ...projection];
  const times = points.map((point) => point.at);
  if (deadline) times.push(deadline);
  let start = Math.min(...times);
  let end = Math.max(...times);
  if (end - start < 60_000) { start -= 30_000; end += 30_000; }
  const top = Math.max(1, ...points.map((point) => point.lag)) * 1.1;
  const x = (at) => PAD.left + ((at - start) / (end - start)) * (W - PAD.left - PAD.right);
  const y = (lag) => PAD.top + (1 - lag / top) * (H - PAD.top - PAD.bottom);
  const root = svg('svg', { viewBox: `0 0 ${W} ${H}`, role: 'img', class: 'catch-up-chart',
    'aria-label': 'Retard observé et rattrapage projeté. Les valeurs sont détaillées sous le graphique.' });
  root.append(svg('line', { x1: PAD.left, y1: y(0), x2: W - PAD.right, y2: y(0), class: 'axis' }));
  root.append(svg('line', { x1: PAD.left, y1: PAD.top, x2: PAD.left, y2: y(0), class: 'axis' }));
  root.append(svg('text', { x: PAD.left - 6, y: PAD.top + 8, 'text-anchor': 'end', class: 'tick' }, `${NUMBER.format(Math.round(top))}`));
  root.append(svg('text', { x: PAD.left - 6, y: PAD.top + 22, 'text-anchor': 'end', class: 'tick' }, 'msg'));
  root.append(svg('text', { x: PAD.left - 6, y: y(0), 'text-anchor': 'end', class: 'tick' }, '0'));
  root.append(svg('text', { x: PAD.left, y: H - 8, class: 'tick' }, CLOCK.format(start)));
  root.append(svg('text', { x: W - PAD.right, y: H - 8, 'text-anchor': 'end', class: 'tick' }, CLOCK.format(end)));
  if (observed.length > 1) {
    root.append(svg('polyline', { points: observed.map((point) => `${x(point.at)},${y(point.lag)}`).join(' '), class: 'observed' }));
  }
  observed.forEach((point) => root.append(svg('circle', { cx: x(point.at), cy: y(point.lag), r: 3.5, class: 'observed-point' })));
  if (projection.length) {
    root.append(svg('polyline', { points: projection.map((point) => `${x(point.at)},${y(point.lag)}`).join(' '), class: 'projection' }));
    const eta = projection.at(-1);
    root.append(svg('circle', { cx: x(eta.at), cy: y(0), r: 3.5, class: 'projection-point' }));
  }
  if (deadline) {
    root.append(svg('line', { x1: x(deadline), y1: PAD.top, x2: x(deadline), y2: y(0), class: 'deadline' }));
    root.append(svg('text', { x: x(deadline) - 4, y: PAD.top + 10, 'text-anchor': 'end', class: 'tick deadline-label' },
      `échéance ${CLOCK.format(deadline)}`));
  }
  return root;
}

function fact(label, value) {
  const row = el('div', 'definition-row');
  row.append(el('span', 'label', label), value);
  return row;
}

function measuredText(candidate, format) {
  const value = measured(candidate);
  if (value.value === null) {
    const node = el('span', 'unmeasured', 'non mesuré');
    node.title = value.reason;
    return node;
  }
  return el('span', 'mono', format(value.value));
}

function verdictSentence(points, deadline, verdict) {
  if (!deadline) return null;
  if (verdict === 'CAUGHT_UP') return ['OK', 'Déjà à jour : rien à rattraper avant l’échéance.'];
  if (points.eta === null) return ['UNKNOWN', 'Pas d’estimation : on ne peut pas dire si l’échéance sera tenue.'];
  return points.eta <= deadline
    ? ['OK', `Rattrapage projeté à ${CLOCK.format(points.eta)}, avant l’échéance — si les deux débits se maintiennent.`]
    : ['ERROR', `Rattrapage projeté à ${CLOCK.format(points.eta)}, après l’échéance.`];
}

function draw(host, estimate, trend, deadlineText = '') {
  const points = catchUpPoints(estimate.data, trend.data);
  const [state, label] = catchUpVerdict(estimate.data?.verdict);
  const body = el('div', 'catch-up-body');
  const head = el('div', 'catch-up-head');
  head.append(stateTag(state, label));
  const field = el('label', 'catch-up-deadline');
  const input = document.createElement('input');
  input.type = 'time';
  input.value = deadlineText;
  input.setAttribute('aria-label', 'Échéance à tenir');
  field.append(el('span', null, 'Échéance'), input);
  head.append(field);
  body.append(head);
  const deadline = deadlineFrom(deadlineText);
  if (points.observed.length) body.append(chart(points, deadline));
  else body.append(el('p', 'hint', 'Aucun retard mesuré à dessiner : le premier relevé de ce groupe vient peut-être d’être pris.'));
  const sentence = verdictSentence(points, deadline, estimate.data?.verdict);
  if (sentence) body.append(el('p', `catch-up-sentence state-${sentence[0].toLowerCase()}`, sentence[1]));
  body.append(el('p', 'hint', 'Trait plein : retard observé (relevé précédent et courant). Pointillé : projection à débits '
    + 'constants, pas une promesse.'));
  const data = estimate.data || {};
  body.append(fact('Retard', measuredText(data.backlogRecords, (value) => `${NUMBER.format(value)} msg`)));
  body.append(fact('Production', measuredText(data.productionRate, (value) => `${NUMBER.format(value)} msg/s`)));
  body.append(fact('Consommation', measuredText(data.consumptionRate, (value) => `${NUMBER.format(value)} msg/s`)));
  body.append(fact('Rattrapé vers', measuredText(data.estimatedCatchUpAt, (value) => CLOCK.format(Date.parse(value)))));
  if (data.explanation) body.append(fact('Explication de l’outil', el('span', 'muted', data.explanation)));
  if (trend.unavailable) body.append(el('p', 'hint', `Tendance indisponible : ${trend.unavailable}`));
  input.addEventListener('change', () => draw(host, estimate, trend, input.value));
  host.replaceChildren(body);
}

/** Un dépliant par groupe : rien n'est lu tant qu'on ne l'ouvre pas. */
export function catchUpPanel(topic, groupId) {
  const details = el('details', 'catch-up');
  details.append(el('summary', null, 'Rattrapage projeté'));
  const host = el('div');
  details.append(host);
  let loaded = false;
  details.addEventListener('toggle', async () => {
    if (!details.open || loaded) return;
    loaded = true;
    host.replaceChildren(el('p', 'state loading', 'Lecture du rattrapage…'));
    const path = `${BASE}/topics/${encodeURIComponent(topic)}/groups/${encodeURIComponent(groupId)}`;
    const settle = (promise) => promise.then((value) => value, (error) => ({ unavailable: error.message || 'lecture en échec' }));
    const [estimate, trend] = await Promise.all([settle(api(`${path}/catch-up`)), settle(api(`${path}/trend`))]);
    if (estimate.unavailable) {
      host.replaceChildren(el('p', 'hint', `Estimation indisponible : ${estimate.unavailable}`));
      loaded = false;
      return;
    }
    draw(host, estimate, trend);
  });
  return details;
}
