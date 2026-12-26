// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// La carte des flux Kafka : producteurs → topics → groupes → services aval → dépendances, en
// colonnes fixes plutôt qu'en disposition par forces — lisible sans bibliothèque, stable d'un
// sondage à l'autre. SVG écrit à la main : la console n'a pas d'étape de build.
//
// Trois encodages, chacun doublé d'un texte (légende, titre de nœud) : le trait de l'arête dit son
// origine, la pastille du groupe dit le verdict de retard de l'outil, la hachure dit « non mesuré ».
// Un clic sur un nœud surligne tout ce qui en dépend en amont et en aval : le rayon d'impact.

import { el } from './core.js';
import { layout, reach } from './flow-graph.js';

const NS = 'http://www.w3.org/2000/svg';
const NODE_W = 172;
const NODE_H = 34;
const COL_GAP = 56;
const COMPACT_GAP = 34;
const ROW_GAP = 12;
const HEAD = 30;

const ORIGIN_LABELS = { declared: 'déclaré', observed: 'observé', 'declared+observed': 'déclaré et observé' };
// Verdicts de `kex_consumer_lag`, traduits, jamais recalculés.
const LAG = {
  CAUGHT_UP: ['OK', 'À jour', '✓'],
  BEHIND: ['WARNING', 'En retard', '!'],
  STALLED: ['ERROR', 'À l’arrêt', '✕'],
  NOT_MEASURED: ['UNKNOWN', 'Retard non mesuré', '?'],
};
const KIND_LABELS = { producer: 'producteur', topic: 'topic', group: 'groupe', consumer: 'service', dependency: 'dépendance' };

function svg(tag, attributes = {}, text) {
  const node = document.createElementNS(NS, tag);
  Object.entries(attributes).forEach(([key, value]) => { if (value !== undefined && value !== null) node.setAttribute(key, value); });
  if (text !== undefined) node.textContent = text;
  return node;
}

function truncate(text, max) {
  return text.length > max ? `${text.slice(0, max - 1)}…` : text;
}

function nodeTitle(item) {
  const parts = [`${KIND_LABELS[item.kind]} ${item.name}`, `origine : ${ORIGIN_LABELS[item.origin] || item.origin}`];
  if (item.kind === 'group') parts.push(`retard : ${(LAG[item.verdict] || LAG.NOT_MEASURED)[1]}`);
  if (item.owner) parts.push(`équipe : ${item.owner}`);
  if (item.deadLetter) parts.push('file de rebut');
  return parts.join(' · ');
}

/**
 * @param graph    le graphe de {@code buildFlowGraph}
 * @param onOpen   appelé avec un nœud quand on l'ouvre (double clic ou Entrée)
 * @param compact  version réduite du Centre d'opérations : nœuds plus étroits, pas de légende
 */
export function flowMap(graph, { onOpen, compact = false } = {}) {
  const figure = el('figure', compact ? 'flow-map compact' : 'flow-map');
  const columns = layout(graph);
  const width = compact ? NODE_W - 28 : NODE_W;
  const gap = compact ? COMPACT_GAP : COL_GAP;
  const position = new Map();
  let rows = 0;
  columns.forEach((column, index) => {
    rows = Math.max(rows, column.nodes.length);
    column.nodes.forEach((item, row) => position.set(item.id, {
      x: index * (width + gap), y: HEAD + row * (NODE_H + ROW_GAP), item,
    }));
  });
  const totalW = Math.max(1, columns.length * (width + gap) - gap);
  const totalH = HEAD + Math.max(1, rows) * (NODE_H + ROW_GAP);
  const root = svg('svg', { viewBox: `-2 0 ${totalW + 4} ${totalH}`, width: totalW + 4, height: totalH, role: 'group',
    'aria-label': `Carte des flux : ${graph.nodes.length} nœuds, ${graph.edges.length} liens. Chaque nœud est un bouton.` });
  root.classList.add('flow-map-svg');
  // Pleine largeur quand la carte tient ; en dessous de 85 % de sa taille, elle défile plutôt que
  // de rendre ses libellés illisibles.
  root.setAttribute('width', '100%');
  root.removeAttribute('height');
  root.style.minWidth = `${Math.round((totalW + 4) * 0.85)}px`;
  root.style.maxWidth = `${Math.round((totalW + 4) * 1.15)}px`;

  columns.forEach((column, index) => {
    root.append(svg('text', { x: index * (width + gap), y: 14, class: 'flow-col-label' }, column.label));
  });

  const edgeLayer = svg('g', { class: 'flow-edges' });
  const edgeNodes = [];
  for (const item of graph.edges) {
    const from = position.get(item.from);
    const to = position.get(item.to);
    if (!from || !to) continue;
    const x1 = from.x + width;
    const y1 = from.y + NODE_H / 2;
    const x2 = to.x;
    const y2 = to.y + NODE_H / 2;
    const bend = Math.max(24, (x2 - x1) / 2);
    const path = svg('path', { d: `M${x1},${y1} C${x1 + bend},${y1} ${x2 - bend},${y2} ${x2},${y2}`, class: 'flow-edge' });
    path.dataset.origin = item.origin;
    const target = to.item;
    if (target.kind === 'group') path.dataset.state = (LAG[target.verdict] || LAG.NOT_MEASURED)[0];
    path.dataset.from = item.from;
    path.dataset.to = item.to;
    path.append(svg('title', {}, `${from.item.name} → ${target.name} (${ORIGIN_LABELS[item.origin] || item.origin})`));
    edgeLayer.append(path);
    edgeNodes.push(path);
  }
  root.append(edgeLayer);

  const nodeLayer = svg('g', { class: 'flow-nodes' });
  const nodeElements = new Map();
  for (const { x, y, item } of position.values()) {
    const group = svg('g', { class: 'flow-node', transform: `translate(${x},${y})`, tabindex: '0', role: 'button',
      'aria-label': nodeTitle(item) });
    group.dataset.kind = item.kind;
    group.dataset.id = item.id;
    group.dataset.origin = item.origin;
    if (item.deadLetter) group.dataset.deadLetter = 'true';
    const state = item.kind === 'group' ? (LAG[item.verdict] || LAG.NOT_MEASURED) : null;
    if (state) group.dataset.state = state[0];
    group.append(svg('title', {}, nodeTitle(item)));
    group.append(svg('rect', { width, height: NODE_H, rx: 6, class: 'flow-node-box' }));
    if (state) {
      group.append(svg('rect', { width: 4, height: NODE_H, rx: 2, class: 'flow-node-bar' }));
      group.append(svg('text', { x: width - 10, y: NODE_H / 2 + 4, class: 'flow-node-mark', 'text-anchor': 'end' }, state[2]));
    }
    // Place du libellé : la largeur du nœud moins la marge et, s'il y en a une, la marque à droite.
    const room = width - 16 - (state || item.deadLetter ? 30 : 6);
    const label = svg('text', { x: 12, y: NODE_H / 2 + 4, class: 'flow-node-label' },
      truncate(item.name, Math.max(6, Math.floor(room / (compact ? 6.8 : 7.4)))));
    group.append(label);
    if (item.deadLetter) group.append(svg('text', { x: width - 10, y: NODE_H / 2 + 4, class: 'flow-node-mark', 'text-anchor': 'end' }, 'DLQ'));
    nodeLayer.append(group);
    nodeElements.set(item.id, group);
  }
  root.append(nodeLayer);

  let selected = null;
  const status = el('p', 'flow-map-status hint');
  status.setAttribute('aria-live', 'polite');
  const select = (id) => {
    selected = selected === id ? null : id;
    const scope = selected ? reach(graph, selected).all : null;
    root.classList.toggle('has-selection', Boolean(scope));
    nodeElements.forEach((node, nodeId) => {
      node.classList.toggle('in-reach', Boolean(scope?.has(nodeId)));
      node.classList.toggle('is-selected', nodeId === selected);
    });
    edgeNodes.forEach((path) => path.classList.toggle('in-reach',
      Boolean(scope?.has(path.dataset.from) && scope?.has(path.dataset.to))));
    if (!selected) {
      status.textContent = 'Cliquez un nœud pour surligner ce qui en dépend, en amont et en aval.';
      return;
    }
    const item = graph.nodes.find((candidate) => candidate.id === selected);
    const touched = scope.size - 1;
    status.textContent = `${KIND_LABELS[item.kind]} ${item.name} : ${touched} nœud(s) relié(s) en amont ou en aval`
      + `${onOpen ? ' — double-cliquez ou Entrée pour ouvrir le détail' : ''}.`;
  };
  nodeElements.forEach((node, id) => {
    node.addEventListener('click', () => select(id));
    node.addEventListener('dblclick', () => onOpen?.(graph.nodes.find((item) => item.id === id)));
    node.addEventListener('keydown', (event) => {
      if (event.key === 'Enter') { event.preventDefault(); onOpen?.(graph.nodes.find((item) => item.id === id)); }
      else if (event.key === ' ') { event.preventDefault(); select(id); }
      else if (event.key === 'Escape' && selected) { select(selected); }
    });
  });

  const scroller = el('div', 'flow-map-scroll scroll-x');
  scroller.append(root);
  figure.append(scroller);
  if (!compact) figure.append(legend());
  figure.append(status);
  select(null);
  return figure;
}

function legend() {
  const caption = el('figcaption', 'flow-legend');
  const swatch = (origin, label) => {
    const item = el('span', 'flow-legend-item');
    const line = svg('svg', { viewBox: '0 0 28 8', width: 28, height: 8, 'aria-hidden': 'true' });
    const path = svg('path', { d: 'M0,4 L28,4', class: 'flow-edge' });
    path.dataset.origin = origin;
    line.append(path);
    item.append(line, el('span', null, label));
    return item;
  };
  caption.append(swatch('declared+observed', 'déclaré et observé'), swatch('declared', 'déclaré seulement'),
    swatch('observed', 'observé seulement'));
  Object.values(LAG).forEach(([state, label, mark]) => {
    const item = el('span', 'flow-legend-item');
    const tag = el('span', 'state-tag');
    tag.dataset.state = state;
    tag.append(el('span', 'state-mark', mark), el('span', null, label));
    item.append(tag);
    caption.append(item);
  });
  return caption;
}
