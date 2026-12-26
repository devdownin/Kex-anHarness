// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Les petits dessins des derniers cycles : grille d'états, barres d'un compteur, répartition des
// processus. La couleur vient de la feuille de style, le glyphe double toujours un état anormal.

import { clockTime, duration, el } from './core.js';
import { describeCells } from './cycle-series.js';

const NS = 'http://www.w3.org/2000/svg';
const CELL = 10;
const STEP = 12;
const CELL_H = 18;
/**
 * Les glyphes des pastilles (▲ ✕ ?), dessinés autour de zéro et non écrits : à cette taille, un texte
 * passerait sous le plancher de 12 px et dépendrait de la police.
 */
const GLYPHS = { WARNING: 'M0-3 3 2.5H-3Z', ERROR: 'M-2.5-2.5 2.5 2.5M2.5-2.5-2.5 2.5',
  UNKNOWN: 'M-1.8-1.6A1.8 1.8 0 1 1 .9 0Q0 .5 0 1.3M0 3.1V3.2' };
const STATE_WORDS = { OK: 'OK', WARNING: 'Attention', ERROR: 'Erreur', UNKNOWN: 'Inconnu' };

function svg(tag, attributes = {}, text) {
  const node = document.createElementNS(NS, tag);
  Object.entries(attributes).forEach(([name, value]) => node.setAttribute(name, value));
  if (text !== undefined) node.textContent = text;
  return node;
}

function drawing(className, width, height, label) {
  return svg('svg', { class: className, viewBox: `0 0 ${width} ${height}`, width, height, role: 'img', 'aria-label': label });
}

function stateCell(state, x, y, width, height, title) {
  const group = svg('g', { class: 'cycle-cell', 'data-state': state || 'NONE' });
  if (title) group.append(svg('title', {}, title));
  group.append(svg('rect', { x: x + .5, y: y + .5, width: width - 1, height: height - 1, rx: 2.5 }));
  // Un état sain n'a pas de glyphe : c'est l'anomalie que l'œil doit trouver.
  if (GLYPHS[state]) {
    group.append(svg('path', { class: 'cycle-glyph', d: GLYPHS[state], transform: `translate(${x + width / 2} ${y + height / 2})` }));
  }
  return group;
}

/** Un processus, une case par cycle, du plus ancien au plus récent. */
export function stateStrip(cells) {
  const strip = drawing('cycle-strip', cells.length * STEP, CELL_H, describeCells(cells, clockTime));
  cells.forEach((cell, index) => {
    const detail = cell.state
      ? `${STATE_WORDS[cell.state] || cell.state}${cell.delayMillis == null ? '' : ` · retard ${duration(cell.delayMillis)}`}`
      : cell.failed ? 'cycle en échec, aucun relevé' : 'aucun relevé';
    strip.append(stateCell(cell.state, index * STEP, 0, CELL, CELL_H, `${clockTime(cell.at)} · ${detail}`));
  });
  return strip;
}

export function stripLegend(count) {
  const legend = el('p', 'cycle-legend');
  [...Object.entries(STATE_WORDS), [null, 'Aucun relevé']].forEach(([state, label]) => {
    const item = el('span');
    const swatch = svg('svg', { class: 'cycle-strip', viewBox: `0 0 ${CELL} ${CELL}`, width: CELL, height: CELL, 'aria-hidden': 'true' });
    swatch.append(stateCell(state, 0, 0, CELL, CELL));
    item.append(swatch, label);
    legend.append(item);
  });
  legend.append(el('span', 'cycle-legend-order', count > 1 ? `${count} derniers cycles, du plus ancien au plus récent` : 'Dernier cycle'));
  return legend;
}

/** Une barre par cycle ; `null` = non mesuré, dessiné en pointillés à la base et jamais comme un zéro. */
export function cycleBars(values, { label, format = String } = {}) {
  const known = values.filter((value) => value != null);
  if (known.length < 2) return null;
  const width = 96;
  const height = 24;
  const step = width / values.length;
  const max = Math.max(...known, 1);
  const missing = values.length - known.length;
  const bars = drawing('cycle-bars', width, height, `${label} sur les ${values.length} derniers cycles : de ${format(Math.min(...known))} à `
    + `${format(Math.max(...known))}${missing ? `, dont ${missing} non mesuré${missing > 1 ? 's' : ''}` : ''}`);
  // Une carte étroite resserre les barres au lieu de les laisser déborder.
  bars.setAttribute('preserveAspectRatio', 'none');
  values.forEach((value, index) => {
    const x = index * step;
    if (value == null) {
      bars.append(svg('line', { class: 'missing', x1: x, x2: x + step - 1.5, y1: height - 1, y2: height - 1 }));
      return;
    }
    const size = Math.max((value / max) * height, 1.5);
    bars.append(svg('rect', { class: value ? 'bar' : 'bar zero', x, y: height - size, width: Math.max(step - 1.5, 1), height: size, rx: 1 }));
  });
  return bars;
}

/** La répartition des processus par état, le pire d'abord ; le texte de la carte en donne les nombres. */
export function stateShare(counts) {
  const entries = ['ERROR', 'WARNING', 'UNKNOWN', 'OK'].map((state) => [state, counts[state] || 0]).filter(([, count]) => count);
  const total = entries.reduce((sum, [, count]) => sum + count, 0);
  if (!total) return null;
  const width = 96;
  const share = drawing('cycle-strip', width, CELL_H, entries.map(([state, count]) => `${count} ${STATE_WORDS[state]}`).join(', '));
  let x = 0;
  entries.forEach(([state, count]) => {
    const size = (count / total) * width;
    share.append(stateCell(state, x, 0, Math.max(size - 2, 2), CELL_H));
    x += size;
  });
  return share;
}
