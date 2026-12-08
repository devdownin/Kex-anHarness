// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Le rendu A2UI 1.0 de la console, sans dépendance ni étape de build : chaque composant devient des
// éléments créés un par un, leur texte posé par `textContent`, jamais par `innerHTML`. Une valeur
// vient d'un résultat d'outil : la traiter en HTML serait un XSS sur l'origine de l'API.
//
// Un composant que les catalogues ne déclarent pas n'est pas dessiné ; l'erreur est rendue à
// l'appelant, qui la consigne. La règle du protocole est la même : jamais de repli deviné.

import { el, sortable, stateTag } from './core.js';
import { coverageSentence, stopReasonLabel } from './vocabulary.js';
import {
  apply, createStore, formatCount, isSupported, measuredDisplay, resolveDynamic, resolvePath, toneState,
} from './a2ui-model.js';

// Un arbre plus profond n'est pas une vue d'exploitation, c'est une boucle ou une erreur.
const MAX_DEPTH = 24;

/**
 * Dessine la vue d'un événement `surface` du flux du chat.
 *
 * @returns {{ node: HTMLElement|null, errors: object[] }} `node` vaut null quand rien n'a pu être
 *          dessiné : mieux vaut pas de vue qu'une vue vide qui se lirait « rien à signaler ».
 */
export function renderSurfaceEvent(event) {
  const store = createStore();
  const errors = [];
  for (const message of Array.isArray(event?.messages) ? event.messages : []) errors.push(...apply(store, message));
  const surface = store.get(event?.surfaceId) ?? [...store.values()][0];
  if (!surface || !surface.components.has('root')) {
    errors.push({ code: 'VALIDATION_ERROR', message: 'Surface sans composant racine', surfaceId: event?.surfaceId ?? null });
    return { node: null, errors };
  }
  const context = { surface, errors };
  const content = render(context, 'root', '', 0, new Set());
  if (!content) return { node: null, errors };
  const section = el('section', 'a2ui-surface');
  section.dataset.surfaceId = surface.id;
  section.setAttribute('aria-label', `Vue du résultat de ${event.tool || 'l’outil'}`);
  section.append(content);
  const origin = el('p', 'a2ui-origin',
    `Vue tirée du résultat de ${event.tool || 'l’outil'} : aucune valeur n’y est écrite par le modèle.`);
  section.append(origin);
  return { node: section, errors };
}

function render(context, id, scope, depth, ancestors) {
  const { surface, errors } = context;
  const component = surface.components.get(id);
  if (!component) {
    errors.push({ code: 'VALIDATION_ERROR', message: `Composant absent : ${id}`, surfaceId: surface.id });
    return null;
  }
  if (depth > MAX_DEPTH || ancestors.has(id)) {
    errors.push({ code: 'VALIDATION_ERROR', message: `Arbre cyclique ou trop profond : ${id}`, surfaceId: surface.id });
    return null;
  }
  if (!isSupported(component, surface)) {
    errors.push({ code: 'VALIDATION_ERROR', message: `Composant hors catalogue : ${component.component}`, surfaceId: surface.id });
    return null;
  }
  const value = (property) => resolveDynamic(component[property], surface.dataModel, scope);
  const nested = new Set(ancestors).add(id);
  const children = () => childNodes(context, component.children, scope, depth + 1, nested);
  const draw = RENDERERS[component.component];
  const node = draw(component, value, children, () => render(context, component.child, scope, depth + 1, nested));
  if (node && component['@accessibility']?.label) {
    const label = resolveDynamic(component['@accessibility'].label, surface.dataModel, scope);
    if (label) node.setAttribute('aria-label', String(label));
  }
  return node;
}

/** Une liste fixe d'identifiants, ou un gabarit répété sur un tableau du modèle (portée relative). */
function childNodes(context, children, scope, depth, ancestors) {
  if (Array.isArray(children)) {
    return children.map((child) => render(context, child, scope, depth, ancestors)).filter(Boolean);
  }
  if (children && typeof children === 'object' && typeof children.path === 'string') {
    const base = children.path.startsWith('/') ? children.path : `${scope}/${children.path}`;
    const items = resolvePath(context.surface.dataModel, base);
    if (!Array.isArray(items)) return [];
    return items.map((_, index) => render(context, children.componentId, `${base}/${index}`, depth, ancestors))
      .filter(Boolean);
  }
  return [];
}

const text = (candidate) => (candidate === undefined || candidate === null ? '' : String(candidate));

const RENDERERS = {
  Text(component, value) {
    const content = text(value('text'));
    if (!content) return null;
    return el('p', component.variant === 'caption' ? 'a2ui-text hint' : 'a2ui-text', content);
  },
  Row(component, value, children) {
    const row = el('div', 'a2ui-row');
    if (component.align) row.dataset.align = component.align;
    row.append(...children());
    return row.childElementCount ? row : null;
  },
  Column(component, value, children) {
    const column = el('div', 'a2ui-column');
    column.append(...children());
    return column.childElementCount ? column : null;
  },
  Card(component, value, children, child) {
    const inner = child();
    if (!inner) return null;
    const card = el('div', 'a2ui-card');
    card.append(inner);
    return card;
  },
  Title(component, value) {
    const title = el('p', 'a2ui-title', text(value('text')));
    title.setAttribute('role', 'heading');
    title.setAttribute('aria-level', '3');
    return title;
  },
  StatusBadge(component, value) {
    return badge(text(value('text')) || 'UNKNOWN', text(value('tone')));
  },
  MeasuredValue(component, value) {
    const shown = measuredDisplay(value('value'), component.format, component.unit);
    const box = el('div', 'a2ui-measure');
    box.append(el('span', 'a2ui-measure-label', text(value('label'))));
    const figure = el('span', shown.measured ? 'a2ui-measure-value mono' : 'a2ui-measure-value unmeasured', shown.text);
    if (shown.reason) figure.title = shown.reason;
    box.append(figure);
    // La raison se lit sans survol : sur un téléphone, une infobulle n'existe pas.
    if (shown.reason) box.append(el('span', 'a2ui-measure-reason hint', shown.reason));
    return box;
  },
  CoverageBanner(component, value) {
    return coverageBanner(value('coverage'), value('warnings'), value('truncated'));
  },
  DataTable(component, value) {
    return dataTable(component, value);
  },
};

function badge(word, tone) {
  const tag = stateTag(toneState(tone), word);
  tag.classList.add('a2ui-badge');
  return tag;
}

function coverageBanner(coverage, warnings, truncated) {
  const box = el('div', 'a2ui-coverage');
  if (coverage && typeof coverage === 'object' && coverage.complete) {
    const elapsed = typeof coverage.elapsedMs === 'number' ? ` en ${formatCount(coverage.elapsedMs)} ms` : '';
    box.append(el('p', 'hint', `Relevé complet${elapsed}.`));
  } else {
    // Sans enveloppe, on ne sait pas si le relevé est allé au bout : la phrase le dit.
    const sentence = coverageSentence(coverage && typeof coverage === 'object' ? coverage : { stopReason: null });
    const note = el('p', sentence.tone === 'unknown' ? 'hint' : 'banner', sentence.text);
    if (coverage?.stopReason) note.title = `Motif d’arrêt : ${stopReasonLabel(coverage.stopReason)}`;
    box.append(note);
  }
  for (const warning of Array.isArray(warnings) ? warnings : []) {
    if (!warning?.message) continue;
    const severe = warning.severity === 'CRITICAL' || warning.severity === 'WARN';
    box.append(el('p', severe ? 'banner' : 'hint', String(warning.message)));
  }
  if (truncated === true) {
    box.append(el('p', 'banner', 'Réponse tronquée par le serveur : la liste n’est pas complète.'));
  }
  return box;
}

function dataTable(component, value) {
  const columns = Array.isArray(component.columns)
    ? component.columns.filter((column) => column && typeof column.key === 'string') : [];
  const rows = value('rows');
  const wrap = el('div', 'a2ui-table');
  const caption = text(value('caption'));
  if (!Array.isArray(rows) || !rows.length || !columns.length) {
    if (caption) wrap.append(el('p', 'a2ui-caption', caption));
    wrap.append(el('p', 'hint', Array.isArray(rows) ? 'Aucune ligne rendue par l’outil.' : 'Lignes illisibles dans la vue.'));
    return wrap;
  }
  const table = el('table', 'grid');
  if (caption) table.append(el('caption', 'a2ui-caption', caption));
  const head = el('thead');
  const headRow = el('tr');
  columns.forEach((column) => headRow.append(el('th', null, column.label ?? column.key)));
  head.append(headRow);
  const body = el('tbody');
  for (const row of rows) {
    const line = el('tr');
    columns.forEach((column) => line.append(cell(column, row && typeof row === 'object' ? row : {})));
    body.append(line);
  }
  table.append(head, body);
  const scroll = el('div', 'scroll-x');
  scroll.append(sortable(table));
  wrap.append(scroll);
  const note = text(value('note'));
  if (note) wrap.append(el('p', 'hint', note));
  return wrap;
}

/** Le tiret cadratin est le « rien à afficher » de toute la console, que `sortable` sait ignorer. */
const ABSENT = '—';

function cell(column, row) {
  const raw = row[column.key];
  const td = el('td');
  if (column.kind === 'measured') {
    const shown = measuredDisplay(raw, column.format, column.unit);
    const span = el('span', shown.measured ? 'mono' : 'unmeasured', shown.text);
    if (shown.reason) span.title = shown.reason;
    td.append(span);
    if (shown.sort !== null) td.dataset.sort = shown.sort;
  } else if (column.kind === 'number') {
    if (typeof raw === 'number' && Number.isFinite(raw)) {
      td.append(el('span', 'mono', formatCount(raw)));
      td.dataset.sort = String(raw);
    } else {
      td.textContent = ABSENT;
    }
  } else if (column.kind === 'badge') {
    td.append(badge(text(raw) || 'UNKNOWN', text(row[column.toneKey])));
    td.dataset.sort = text(raw);
  } else {
    td.textContent = text(raw) || ABSENT;
  }
  return td;
}
