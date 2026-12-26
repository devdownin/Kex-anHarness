// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Les dessins de l'agent : frise d'activité, devenir des décisions, erreur de prévision. Les nombres
// restent écrits à côté de chaque forme : la couleur et la taille ne portent jamais seules le sens.

import { el, stateMark } from './core.js';

const NS = 'http://www.w3.org/2000/svg';

function svg(tag, attributes = {}, text) {
  const node = document.createElementNS(NS, tag);
  Object.entries(attributes).forEach(([name, value]) => node.setAttribute(name, String(value)));
  if (text !== undefined) node.textContent = text;
  return node;
}

const LANE_H = 30;
const SLOT = 10;

/** Un rang de barres par type d'événement ; la même échelle pour tous, sinon les rangs se compareraient à tort. */
export function activityFrieze(data, { formatSlot, unread = [] }) {
  const figure = el('figure', 'activity-frieze');
  data.lanes.forEach((lane) => {
    const row = el('div', 'frieze-row');
    row.append(el('span', 'frieze-label', lane.label));
    if (unread.includes(lane.id)) {
      row.append(el('span', 'frieze-unread', 'non lu'), el('span', 'frieze-total', '—'));
      figure.append(row);
      return;
    }
    const total = `${lane.total}${lane.failed ? ` · ${stateMark('ERROR')} ${lane.failed}` : ''}`;
    const width = lane.cells.length * SLOT;
    const drawing = svg('svg', { class: 'frieze-bars', viewBox: `0 0 ${width} ${LANE_H}`, preserveAspectRatio: 'none', role: 'img',
      'aria-label': `${lane.label} : ${lane.total} sur ${lane.cells.length} ${data.unit}${lane.cells.length > 1 ? 's' : ''}`
        + `${lane.failed ? `, dont ${lane.failed} en erreur` : ''}` });
    lane.cells.forEach((cell, index) => {
      const x = index * SLOT + 1;
      const slot = svg('g');
      slot.append(svg('title', {}, `${formatSlot(cell.at)} · ${cell.count}${cell.failed ? `, dont ${cell.failed} en erreur` : ''}`));
      // La case entière répond au survol, pas seulement la barre.
      slot.append(svg('rect', { class: 'slot', x: index * SLOT, y: 0, width: SLOT, height: LANE_H }));
      const size = cell.count ? Math.max((cell.count / data.max) * (LANE_H - 2), 3) : 1;
      slot.append(svg('rect', { class: cell.count ? 'bar' : 'bar zero', x, y: LANE_H - size, width: SLOT - 2, height: size }));
      if (cell.failed) {
        const part = (cell.failed / cell.count) * size;
        slot.append(svg('rect', { class: 'bar failed', x, y: LANE_H - part, width: SLOT - 2, height: part }));
      }
      drawing.append(slot);
    });
    row.append(drawing, el('span', lane.failed ? 'frieze-total ko' : 'frieze-total', total));
    figure.append(row);
  });
  const axis = el('div', 'frieze-row frieze-axis');
  const ticks = el('span', 'frieze-ticks');
  const cells = data.lanes[0].cells;
  // Trois repères au plus : une étiquette par case se chevaucherait dès douze heures.
  const marks = cells.length > 4 ? [cells[0], cells[Math.floor(cells.length / 2)]] : [cells[0]];
  marks.forEach((cell) => ticks.append(el('span', null, formatSlot(cell.at))));
  ticks.append(el('span', null, 'maintenant'));
  axis.append(el('span'), ticks, el('span'));
  figure.append(axis);
  return figure;
}

const FLOW = { width: 760, bar: 10, columns: [0, 250, 540], unit: 150, gap: 22, minimum: 3 };

/** Proposées → qui tranche → ce qui est arrivé. Les hauteurs sont proportionnelles au nombre de décisions. */
export function decisionSankey(flow) {
  const scale = FLOW.unit / flow.total;
  const heightOf = (count) => Math.max(count * scale, FLOW.minimum);
  const place = (nodes) => {
    let y = 8;
    return new Map(nodes.map((node) => {
      const spot = { ...node, y, height: heightOf(node.count), in: 0, out: 0 };
      y += Math.max(spot.height, 14) + FLOW.gap - 6;
      return [node.id, spot];
    }));
  };
  const origin = { id: 'all', label: 'Proposées', state: 'NONE', count: flow.total, y: 8, height: heightOf(flow.total), out: 0 };
  const routes = place(flow.routes);
  const outcomes = place(flow.outcomes);
  const bottom = Math.max(...[origin, ...routes.values(), ...outcomes.values()].map((node) => node.y + Math.max(node.height, 14))) + 8;
  const words = (nodes) => nodes.map((node) => `${node.count} ${node.label.toLowerCase()}`).join(', ');
  const root = svg('svg', { class: 'decision-flow', viewBox: `0 0 ${FLOW.width} ${bottom}`, role: 'img',
    'aria-label': `${flow.total} décision${flow.total > 1 ? 's' : ''} : ${words(flow.routes)}${flow.outcomes.length ? ` ; issues : ${words(flow.outcomes)}` : ''}` });

  const ribbon = (from, to, count, x1, x2, state, title) => {
    const thick = heightOf(count);
    const a = from.y + from.out;
    const b = to.y + to.in;
    from.out += thick;
    to.in += thick;
    const mid = (x1 + x2) / 2;
    const path = svg('path', { class: 'flow-ribbon', 'data-state': state,
      d: `M${x1} ${a}C${mid} ${a} ${mid} ${b} ${x2} ${b}V${b + thick}C${mid} ${b + thick} ${mid} ${a + thick} ${x1} ${a + thick}Z` });
    path.append(svg('title', {}, title));
    root.append(path);
  };
  const [x0, x1, x2] = FLOW.columns;
  routes.forEach((node) => ribbon(origin, node, node.count, x0 + FLOW.bar, x1, node.state, `${node.count} · ${node.label}`));
  // Par issue croissante : les rubans d'un même départ ne se croisent pas plus que nécessaire.
  [...outcomes.values()].forEach((target) => flow.links.filter((link) => link.to === target.id)
    .sort((a, b) => [...routes.keys()].indexOf(a.from) - [...routes.keys()].indexOf(b.from))
    .forEach((link) => ribbon(routes.get(link.from), target, link.count, x1 + FLOW.bar, x2, target.state,
      `${link.count} · ${routes.get(link.from).label} → ${target.label}`)));

  const draw = (node, x) => {
    root.append(svg('rect', { class: 'flow-stage', 'data-state': node.state, x, y: node.y, width: FLOW.bar, height: node.height, rx: 2 }));
    const label = svg('text', { class: 'flow-stage-label', x: x + FLOW.bar + 8, y: node.y + Math.max(node.height, 14) / 2 + 4 });
    label.append(svg('tspan', { class: 'count' }, node.count), document.createTextNode(` ${node.label}`));
    root.append(label);
  };
  draw(origin, x0);
  routes.forEach((node) => draw(node, x1));
  outcomes.forEach((node) => draw(node, x2));
  return root;
}

/** L'erreur moyenne de chaque méthode, à partir de zéro ; une erreur non mesurée n'a pas de barre. */
export function errorBars(rows, format) {
  const max = Math.max(...rows.map((row) => row.mae ?? 0), 0) || 1;
  const list = el('ul', 'error-bars');
  rows.forEach((row) => {
    const item = el('li', row.model ? 'error-bar model' : 'error-bar');
    const track = el('span', 'error-track');
    if (row.mae !== null) {
      const fill = el('span', 'error-fill');
      fill.style.width = `${Math.max((row.mae / max) * 100, 0.5)}%`;
      track.append(fill);
    }
    item.append(el('span', 'error-label', row.label), track,
      el('span', row.mae === null ? 'error-value unmeasured' : 'error-value', row.mae === null ? 'non mesurée' : format(row.mae)));
    list.append(item);
  });
  return list;
}
