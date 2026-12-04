// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Timeline corrélée : une bande de temps commune, une piste par nature d'événement (alertes,
// transitions, appels d'outils, décisions, changements Kafka…). Ce qui se passe au même moment se
// lit l'un sous l'autre. Chaque marque porte un titre complet, et la liste des événements suit le
// dessin : le graphique n'est jamais la seule façon de lire une heure.

import { el, stamp } from './core.js';

const NS = 'http://www.w3.org/2000/svg';
const LANE_H = 30;
const LABEL_W = 150;
const W = 1100;
const AXIS_H = 22;
const CLOCK = new Intl.DateTimeFormat('fr-FR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
const DAY = new Intl.DateTimeFormat('fr-FR', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' });
const MARKS = { OK: '✓', WARNING: '!', ERROR: '✕', PENDING: '◷', RUNNING: '◌', UNKNOWN: '?' };

function svg(tag, attributes = {}, text) {
  const node = document.createElementNS(NS, tag);
  Object.entries(attributes).forEach(([key, value]) => node.setAttribute(key, value));
  if (text !== undefined) node.textContent = text;
  return node;
}

/**
 * @param lanes  [{ label, events: [{ at, label, state, detail }] }] ; un événement sans heure
 *               lisible est listé sous le dessin, jamais placé à une heure inventée
 * @param note   une phrase sous le dessin, pour dire ce que la timeline ne contient pas
 */
export function timeline(lanes, { note } = {}) {
  const figure = el('figure', 'timeline');
  const dated = [];
  const undated = [];
  lanes.forEach((lane, index) => (lane.events || []).forEach((event) => {
    const at = Date.parse(event.at);
    (Number.isFinite(at) ? dated : undated).push({ ...event, lane: index, laneLabel: lane.label, time: at });
  }));
  if (!dated.length) {
    figure.append(el('p', 'hint', 'Aucun événement daté à placer sur la timeline.'));
    return figure;
  }
  let start = Math.min(...dated.map((event) => event.time));
  let end = Math.max(...dated.map((event) => event.time));
  if (end - start < 60_000) { start -= 30_000; end += 30_000; }
  const span = end - start;
  const sameDay = new Date(start).toDateString() === new Date(end).toDateString();
  const format = (time) => (sameDay ? CLOCK : DAY).format(time);
  const x = (time) => LABEL_W + 12 + ((time - start) / span) * (W - LABEL_W - 28);
  const height = AXIS_H + lanes.length * LANE_H + 6;
  const root = svg('svg', { viewBox: `0 0 ${W} ${height}`, role: 'img', class: 'timeline-svg',
    'aria-label': `Timeline de ${dated.length} événement(s) sur ${lanes.length} piste(s), de ${format(start)} à ${format(end)}. `
      + 'La liste détaillée suit.' });
  // Graduations : cinq repères, le premier et le dernier aux bornes.
  for (let index = 0; index <= 4; index += 1) {
    const time = start + (span * index) / 4;
    const position = x(time);
    root.append(svg('line', { x1: position, y1: AXIS_H - 4, x2: position, y2: height, class: 'timeline-grid' }));
    root.append(svg('text', { x: position, y: 12, 'text-anchor': index === 0 ? 'start' : index === 4 ? 'end' : 'middle',
      class: 'timeline-tick' }, format(time)));
  }
  lanes.forEach((lane, index) => {
    const y = AXIS_H + index * LANE_H;
    root.append(svg('rect', { x: 0, y, width: W, height: LANE_H, class: index % 2 ? 'timeline-lane odd' : 'timeline-lane' }));
    root.append(svg('text', { x: 8, y: y + LANE_H / 2 + 4, class: 'timeline-lane-label' }, lane.label));
  });
  for (const event of dated) {
    const cx = x(event.time);
    const cy = AXIS_H + event.lane * LANE_H + LANE_H / 2;
    const group = svg('g', { class: 'timeline-event', transform: `translate(${cx},${cy})` });
    group.dataset.state = event.state || 'UNKNOWN';
    group.append(svg('title', {}, `${event.laneLabel} · ${stamp(event.at)} · ${event.label}${event.detail ? ` — ${event.detail}` : ''}`));
    group.append(svg('circle', { r: 7, class: 'timeline-dot' }));
    group.append(svg('text', { y: 3.5, 'text-anchor': 'middle', class: 'timeline-mark' }, MARKS[event.state] || '•'));
    root.append(group);
  }
  const scroll = el('div', 'scroll-x');
  scroll.append(root);
  figure.append(scroll);
  if (note) figure.append(el('figcaption', 'hint', note));

  const details = el('details', 'timeline-list');
  details.append(el('summary', null, `Liste des événements (${dated.length + undated.length})`));
  const list = el('ol', 'compact-list');
  [...dated].sort((left, right) => left.time - right.time).forEach((event) => {
    const item = el('li');
    item.append(el('span', 'muted', `${stamp(event.at)} · ${event.laneLabel} · `), el('span', null, event.label));
    if (event.detail) item.append(el('span', 'muted', ` — ${event.detail}`));
    list.append(item);
  });
  undated.forEach((event) => list.append(el('li', null, `${event.laneLabel} · ${event.label} (heure non rendue)`)));
  details.append(list);
  figure.append(details);
  return figure;
}
