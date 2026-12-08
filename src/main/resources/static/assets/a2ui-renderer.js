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
  actionMessage, apply, createStore, eventAction, formatClock, formatCount, formatDuration, formatTimestamp,
  externalHref, isSupported, measuredDisplay, NAVIGATIONS, navigationHref, resolveDynamic, resolvePath, toneState,
} from './a2ui-model.js';

// Un arbre plus profond n'est pas une vue d'exploitation, c'est une boucle ou une erreur.
const MAX_DEPTH = 24;

/**
 * Dessine la vue d'un événement `surface` du flux du chat.
 *
 * @param {object} [options]
 * @param {(message: object) => Promise<void>} [options.onAction] envoie le message `action` d'un
 *        bouton ; sans lui, les boutons sont dessinés inactifs (une vue rejouée hors du chat).
 * @returns {{ node: HTMLElement|null, errors: object[] }} `node` vaut null quand rien n'a pu être
 *          dessiné : mieux vaut pas de vue qu'une vue vide qui se lirait « rien à signaler ».
 */
export function renderSurfaceEvent(event, options = {}) {
  const store = createStore();
  const errors = [];
  for (const message of Array.isArray(event?.messages) ? event.messages : []) errors.push(...apply(store, message));
  const surface = store.get(event?.surfaceId) ?? [...store.values()][0];
  if (!surface || !surface.components.has('root')) {
    errors.push({ code: 'VALIDATION_ERROR', message: 'Surface sans composant racine', surfaceId: event?.surfaceId ?? null });
    return { node: null, errors };
  }
  const context = { surface, errors, onAction: options.onAction };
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
  const node = draw(component, value, children, () => render(context, component.child, scope, depth + 1, nested),
    context, scope);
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
  HopTimeline(component, value) {
    return hopTimeline(value('hops'), text(value('empty')), text(value('note')));
  },
  Freshness(component, value) {
    const clock = formatClock(value('at'));
    return el('p', 'hint a2ui-freshness', clock ? `Relevé à ${clock}` : 'Heure du relevé inconnue');
  },
  Button(component, value, children, child, context, scope) {
    const name = eventAction(component);
    if (!name) {
      context.errors.push({ code: 'VALIDATION_ERROR', message: `Action non prise en charge : ${component.id}`,
        surfaceId: context.surface.id });
      return null;
    }
    if (NAVIGATIONS.includes(name)) return navigation(component, name, child, context, scope);
    const label = child()?.textContent?.trim() || name;
    const button = el('button', 'ghost a2ui-action', label);
    button.type = 'button';
    button.dataset.action = name;
    if (!context.onAction) {
      button.disabled = true;
      button.title = 'Action indisponible ici';
      return button;
    }
    const surfaceId = context.surface.id;
    button.addEventListener('click', async () => {
      // Tous les boutons de la vue attendent : relancer et poursuivre en même temps produiraient deux
      // vues dont aucune ne dirait laquelle est la dernière.
      const section = button.closest('.a2ui-surface');
      const siblings = section ? [...section.querySelectorAll('.a2ui-action')] : [button];
      if (siblings.some((candidate) => candidate.disabled)) return;
      siblings.forEach((candidate) => { candidate.disabled = true; });
      button.setAttribute('aria-busy', 'true');
      try {
        await context.onAction(actionMessage(surfaceId, name, component.id));
      } finally {
        button.removeAttribute('aria-busy');
        siblings.forEach((candidate) => { candidate.disabled = false; });
      }
    });
    return button;
  },
};

/**
 * Un lien vers la console (examiner une décision) : rien ne part au serveur, la page ouverte relit
 * l'état réel. Son contexte se résout dans la portée du gabarit, comme le texte qui l'entoure.
 */
function navigation(component, name, child, context, scope) {
  const raw = component.action.event.context;
  const resolved = {};
  if (raw && typeof raw === 'object') {
    for (const [key, entry] of Object.entries(raw)) resolved[key] = resolveDynamic(entry, context.surface.dataModel, scope);
  }
  const href = navigationHref(name, resolved);
  if (!href) {
    context.errors.push({ code: 'VALIDATION_ERROR', message: `Lien sans destination valide : ${component.id}`,
      surfaceId: context.surface.id });
    return null;
  }
  const link = el('a', 'ghost a2ui-link', child()?.textContent?.trim() || name);
  link.href = href;
  link.dataset.action = name;
  return link;
}

/**
 * Le chemin d'une clé, un saut par ligne. Une latence non mesurée dit sa raison ; un nombre
 * d'occurrences plafonné se lit « au moins », jamais comme un compte exact.
 */
function hopTimeline(hops, empty, note) {
  const box = el('div', 'a2ui-timeline');
  if (!Array.isArray(hops) || !hops.length) {
    box.append(el('p', Array.isArray(hops) ? 'banner' : 'hint',
      Array.isArray(hops) ? empty || 'Aucun saut rendu par l’outil.' : 'Sauts illisibles dans la vue.'));
    return box;
  }
  const list = el('ol', 'a2ui-hops');
  for (const hop of hops) {
    if (!hop || typeof hop !== 'object') continue;
    const item = el('li', hop.slowest === true ? 'a2ui-hop slowest' : 'a2ui-hop');
    const head = el('div', 'a2ui-hop-head');
    head.append(el('span', 'mono a2ui-hop-topic', text(hop.topic) || '—'));
    if (hop.slowest === true) head.append(badge('le plus lent', 'warning'));
    item.append(head);
    if (hop.latency !== null && hop.latency !== undefined) {
      const shown = measuredDisplay(hop.latency, 'duration');
      const latency = el('p', shown.measured ? 'a2ui-hop-latency' : 'a2ui-hop-latency unmeasured',
        shown.measured ? `+${shown.text} depuis le saut précédent` : `Latence non mesurée : ${shown.reason}`);
      item.append(latency);
    }
    const facts = [];
    const first = formatTimestamp(hop.firstSeenMs);
    if (first) facts.push(`vu à ${first}`);
    if (typeof hop.occurrences === 'number') {
      const count = formatCount(hop.occurrences);
      facts.push(hop.occurrencesCapped === true ? `au moins ${count} occurrences (plafond atteint)`
        : `${count} occurrence${hop.occurrences > 1 ? 's' : ''}`);
    }
    if (typeof hop.firstSeenMs === 'number' && typeof hop.lastSeenMs === 'number' && hop.lastSeenMs > hop.firstSeenMs) {
      facts.push(`présent ${formatDuration(hop.lastSeenMs - hop.firstSeenMs)}`);
    }
    if (typeof hop.partition === 'number' && typeof hop.offset === 'number') {
      facts.push(`partition ${hop.partition} · offset ${formatCount(hop.offset)}`);
    }
    if (facts.length) item.append(el('p', 'hint', facts.join(' · ')));
    if (hop.preview) {
      const preview = el('code', 'a2ui-hop-preview', String(hop.preview));
      item.append(preview);
    }
    list.append(item);
  }
  box.append(list);
  if (note) box.append(el('p', 'hint', note));
  return box;
}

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
    // Un tableau vide dit pourquoi quand la vue le sait (« aucune clé répétée dans l'échantillon ») :
    // la phrase générique ferait lire une absence là où l'outil a dit ce qu'il n'avait pas trouvé.
    const empty = Array.isArray(rows) ? text(value('note')) || 'Aucune ligne rendue par l’outil.' : 'Lignes illisibles dans la vue.';
    wrap.append(el('p', 'hint', empty));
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
  } else if (column.kind === 'link') {
    const label = text(raw) || ABSENT;
    const href = typeof column.hrefKey === 'string' ? externalHref(row[column.hrefKey]) : null;
    if (href) {
      // Nouvel onglet sans `opener` : le livrable ouvert ne pilote pas la console.
      const link = el('a', 'a2ui-external', label);
      link.href = href;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
      td.append(link);
    } else {
      td.textContent = label;
    }
    td.dataset.sort = label;
  } else if (column.kind === 'badge') {
    td.append(badge(text(raw) || 'UNKNOWN', text(row[column.toneKey])));
    td.dataset.sort = text(raw);
  } else {
    td.textContent = text(raw) || ABSENT;
  }
  return td;
}
