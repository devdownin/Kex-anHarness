// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Le rendu A2UI 1.0 de la console, sans dépendance ni étape de build : chaque composant devient des
// éléments créés un par un, leur texte posé par `textContent`, jamais par `innerHTML`. Une valeur
// vient d'un résultat d'outil : la traiter en HTML serait un XSS sur l'origine de l'API.
//
// Un composant que les catalogues ne déclarent pas n'est pas dessiné ; l'erreur est rendue à
// l'appelant, qui la consigne. La règle du protocole est la même : jamais de repli deviné.

import { el, sortable, stateTag } from './core.js';
import { phraseInFrench, verdictInFrench } from './explorer-phrases.js';
import { coverageSentence, stopReasonLabel } from './vocabulary.js';
import {
  actionMessage, apply, createStore, eventAction, formatClock, formatCount, formatDuration, formatTimestamp,
  externalHref, formatAxis, formatMagnitude, isSupported, measuredDisplay, NAVIGATIONS, navigationHref,
  parseMermaidDiff, resolveDynamic, resolvePath, timeSeries, toneState,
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
  const origin = el('p', 'a2ui-origin',
    `Vue tirée du résultat de ${event.tool || 'l’outil'} : aucune valeur n’y est écrite par le modèle.`);
  section.append(...foldable(surface.id, content, origin));
  return { node: section, errors };
}

// ── Vues repliées ────────────────────────────────────────────────────────
//
// Quatre outils sous une réponse faisaient trois écrans. Chaque vue se replie sur sa ligne de titre,
// complétée par son premier chiffre et par ses réserves : replier ne doit jamais cacher qu'un relevé
// est partiel ou qu'une ligne est en échec. Tout est lu dans la vue déjà dessinée, rien n'est recalculé.

/** Ce que la personne a ouvert ou refermé, gardé quand la vue est redessinée. */
const chosen = new Map();

export const keepSurfaceOpen = (surfaceId) => { if (surfaceId) chosen.set(surfaceId, true); };

/** Sans titre à montrer une fois repliée, une vue reste ouverte. */
function foldable(surfaceId, content, origin) {
  const head = content.firstElementChild;
  if (!head || !(head.matches('.a2ui-title') || head.querySelector(':scope > .a2ui-title'))) return [content, origin];
  const fold = el('details', 'a2ui-fold');
  fold.open = true;
  // L'espace utilisateur retient l'état des `details` par libellé : ici l'état tient à la vue.
  fold.dataset.preferenceBound = 'true';
  const line = el('summary');
  line.append(head, glance(content, head));
  line.addEventListener('click', () => chosen.set(surfaceId, !fold.open));
  const body = el('div', 'a2ui-fold-body');
  body.append(content, origin);
  fold.append(line, body);
  return [fold];
}

function glance(content, head) {
  const box = el('span', 'a2ui-glance');
  const figure = content.querySelector('.a2ui-measure');
  if (figure) {
    box.append(el('span', null, `${figure.querySelector('.a2ui-measure-label').textContent} : ${
      figure.querySelector('.a2ui-measure-value').textContent}`));
  }
  const failed = content.querySelectorAll('.state-tag[data-state="ERROR"]').length;
  if (failed && !head.querySelector('.state-tag[data-state="ERROR"]')) {
    box.append(el('span', 'a2ui-glance-note', `${failed} en alerte`));
  }
  if (content.querySelector('.a2ui-coverage .banner')) box.append(el('span', 'a2ui-glance-note', 'relevé avec réserves'));
  return box;
}

const SEVERITY = ['ERROR', 'WARNING', 'UNKNOWN'];

/**
 * Une vue seule reste ouverte ; parmi plusieurs, seule la plus grave l'est, et aucune quand rien
 * n'alerte. Ce que la personne a ouvert ou refermé elle-même passe avant.
 */
export function foldSurfaces(box) {
  const folds = [...box.querySelectorAll('.a2ui-fold')];
  const rank = (fold) => SEVERITY.findIndex((state) => fold.querySelector(`.state-tag[data-state="${state}"]`));
  let worst = null;
  for (const fold of folds) {
    if (rank(fold) >= 0 && (!worst || rank(fold) < rank(worst))) worst = fold;
  }
  for (const fold of folds) {
    const id = fold.closest('.a2ui-surface').dataset.surfaceId;
    fold.open = chosen.get(id) ?? (box.childElementCount === 1 || fold === worst);
  }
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

/** La phrase traduite, l'original au survol ; une phrase inconnue s'affiche telle quelle. */
function say(node, sentence) {
  const french = phraseInFrench(sentence);
  node.textContent = french ?? sentence;
  if (french) node.title = `Rendu par l’outil : ${sentence}`;
  return node;
}

const text = (candidate) => (candidate === undefined || candidate === null ? '' : String(candidate));

const RENDERERS = {
  Text(component, value) {
    const content = text(value('text'));
    if (!content) return null;
    return say(el('p', component.variant === 'caption' ? 'a2ui-text hint' : 'a2ui-text'), content);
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
    if (shown.reason) figure.title = phraseInFrench(shown.reason) ?? shown.reason;
    box.append(figure);
    // La raison se lit sans survol : sur un téléphone, une infobulle n'existe pas.
    if (shown.reason) box.append(say(el('span', 'a2ui-measure-reason hint'), shown.reason));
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
  TimeSeries(component, value) {
    return seriesChart(component, value);
  },
  ExternalLink(component, value) {
    const href = externalHref(value('href'));
    const label = text(value('text'));
    return href && label ? externalLink(label, href) : null;
  },
  Freshness(component, value) {
    const clock = formatClock(value('at'));
    return el('p', 'hint a2ui-freshness', clock ? `Relevé à ${clock}` : 'Heure du relevé inconnue');
  },
  MermaidDiagram(component, value) {
    return mermaidDiagram(text(value('caption')), text(value('source')), text(value('note')));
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

/** Nouvel onglet sans `opener` : la page ouverte ne pilote pas la console. */
function externalLink(label, href) {
  const link = el('a', 'a2ui-external', label);
  link.href = href;
  link.target = '_blank';
  link.rel = 'noopener noreferrer';
  return link;
}

const SVG = 'http://www.w3.org/2000/svg';
const PLOT = { width: 600, height: 120, pad: 4 };

/**
 * Une courbe ou des barres dans le temps. Le dessin s'étire à la largeur disponible ; ses repères sont
 * du texte de la page, donc lisibles sur un téléphone. Une valeur absente interrompt la courbe, et le
 * tableau des valeurs la dit « non mesuré ».
 */
function seriesChart(component, value) {
  const figure = el('figure', 'a2ui-chart');
  const caption = text(value('caption'));
  const note = text(value('note'));
  if (caption) figure.append(el('figcaption', 'a2ui-caption', caption));
  const bars = component.mark === 'bar';
  const chart = timeSeries(value('series'), value('band'), component.mark);
  if (!chart) {
    figure.append(el('p', 'hint', text(value('empty')) || 'Aucun point mesuré à tracer.'));
    if (note) figure.append(el('p', 'hint', note));
    return figure;
  }
  const unit = text(value('unit'));
  const shown = (number) => `${formatMagnitude(number)}${unit ? ` ${unit}` : ''}`;
  const { min, max, start, end } = chart.domain;
  const slot = bars ? barSlot(chart.series) : 0;
  const x = (at) => PLOT.pad + (PLOT.width - 2 * PLOT.pad) * (at - start) / Math.max(1, end + slot - start);
  const y = (number) => PLOT.height - PLOT.pad - (PLOT.height - 2 * PLOT.pad) * (number - min) / (max - min);

  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('viewBox', `0 0 ${PLOT.width} ${PLOT.height}`);
  svg.setAttribute('preserveAspectRatio', 'none');
  svg.setAttribute('role', 'img');
  const shape = (tag, attributes, title) => {
    const node = document.createElementNS(SVG, tag);
    for (const [name, content] of Object.entries(attributes)) node.setAttribute(name, String(content));
    if (title) {
      const tip = document.createElementNS(SVG, 'title');
      tip.textContent = title;
      node.append(tip);
    }
    svg.append(node);
  };
  if (chart.band.length > 1) {
    const edge = [...chart.band.map((point) => `${x(point.at)},${y(point.high)}`),
      ...[...chart.band].reverse().map((point) => `${x(point.at)},${y(point.low)}`)];
    shape('polygon', { points: edge.join(' '), class: 'a2ui-band' });
  }
  if (min <= 0 && max >= 0) shape('line', { x1: 0, x2: PLOT.width, y1: y(0), y2: y(0), class: 'a2ui-baseline' });
  for (const series of chart.series) {
    if (bars) {
      const width = (PLOT.width - 2 * PLOT.pad) * slot / Math.max(1, end + slot - start);
      for (const point of series.points) {
        if (!point.value) continue;
        shape('rect', { x: x(point.at) + width * .1, width: width * .8, y: Math.min(y(point.value), y(0)),
          height: Math.abs(y(0) - y(point.value)), class: 'a2ui-bar' });
      }
    } else {
      let path = '';
      let joined = false;
      for (const point of series.points) {
        if (point.value === null) { joined = false; continue; }
        // Un point isolé entre deux absences n'a pas de ligne : un trait de longueur nulle, à bout
        // rond, le dessine quand même.
        path += joined ? `L${x(point.at)} ${y(point.value)}` : `M${x(point.at)} ${y(point.value)}h0`;
        joined = true;
      }
      if (path) shape('path', { d: path, class: series.projected ? 'a2ui-line projected' : 'a2ui-line' });
    }
  }
  // Une cible plus large que le trait : la valeur se lit au survol de sa colonne.
  const points = chart.series.flatMap((series) => series.points.map((point) => ({ ...point, series })));
  const ordered = [...points].sort((left, right) => left.at - right.at);
  ordered.forEach((point, index) => {
    const left = bars ? x(point.at) : index ? (x(ordered[index - 1].at) + x(point.at)) / 2 : 0;
    const right = bars ? x(point.at + slot) : index < ordered.length - 1 ? (x(ordered[index + 1].at) + x(point.at)) / 2 : PLOT.width;
    shape('rect', { x: left, y: 0, width: Math.max(0, right - left), height: PLOT.height, class: 'a2ui-hit' },
      `${formatAxis(point.at)} · ${point.series.label} : ${point.value === null ? 'non mesuré' : shown(point.value)}`);
  });

  // Des barres toutes à zéro : le haut de l'axe est un choix de cadrage, pas une valeur à annoncer.
  const silent = bars && chart.series.every((series) => series.points.every((point) => !point.value));
  const summary = seriesSummary(chart, shown);
  svg.setAttribute('aria-label', `${caption || 'Courbe'}. ${summary}`);
  const plot = el('div', 'a2ui-plot');
  plot.append(el('span', 'a2ui-scale', silent ? '' : shown(max)), svg, el('span', 'a2ui-scale', shown(min)));
  const axis = el('div', 'a2ui-axis');
  axis.append(el('span', null, formatAxis(start)), el('span', null, formatAxis(end + slot)));
  figure.append(plot, axis);
  if (chart.series.length > 1) {
    const legend = el('p', 'a2ui-legend hint');
    for (const series of chart.series) {
      const entry = el('span', series.projected ? 'a2ui-key projected' : 'a2ui-key', series.label);
      legend.append(entry);
    }
    figure.append(legend);
  }
  figure.append(el('p', 'hint', summary));
  if (note) figure.append(el('p', 'hint', note));
  figure.append(seriesTable(chart, shown));
  return figure;
}

/** La largeur d'une tranche : le plus petit écart entre deux points, une minute s'il n'y en a qu'un. */
function barSlot(series) {
  let slot = Infinity;
  for (const { points } of series) {
    for (let index = 1; index < points.length; index++) slot = Math.min(slot, points[index].at - points[index - 1].at || Infinity);
  }
  return Number.isFinite(slot) ? slot : 60_000;
}

function seriesSummary(chart, shown) {
  const measured = (chart.series.find((series) => !series.projected && series.points.some((point) => point.value !== null))
    ?? chart.series.find((series) => series.points.some((point) => point.value !== null)));
  const points = measured.points.filter((point) => point.value !== null);
  const low = points.reduce((best, point) => (point.value < best.value ? point : best));
  const high = points.reduce((best, point) => (point.value > best.value ? point : best));
  const last = points.at(-1);
  return `${measured.label} : dernière valeur ${shown(last.value)} (${formatAxis(last.at)}), `
    + `minimum ${shown(low.value)}, maximum ${shown(high.value)}.`;
}

function seriesTable(chart, shown) {
  const details = el('details', 'a2ui-values');
  details.append(el('summary', null, 'Voir les valeurs'));
  const table = el('table', 'grid');
  const head = el('tr');
  ['Instant', ...chart.series.map((series) => series.label)].forEach((label) => head.append(el('th', null, label)));
  const thead = el('thead');
  thead.append(head);
  const body = el('tbody');
  const instants = [...new Set(chart.series.flatMap((series) => series.points.map((point) => point.at)))]
    .sort((left, right) => left - right);
  const columns = chart.series.map((series) => new Map(series.points.map((point) => [point.at, point.value])));
  for (const at of instants) {
    const row = el('tr');
    row.append(el('td', null, formatAxis(at)));
    for (const column of columns) {
      const cellValue = column.get(at);
      row.append(cellValue === undefined ? el('td', null, ABSENT)
        : el('td', cellValue === null ? 'unmeasured' : 'mono', cellValue === null ? 'non mesuré' : shown(cellValue)));
    }
    body.append(row);
  }
  table.append(thead, body);
  const scroll = el('div', 'scroll-x');
  scroll.append(table);
  details.append(scroll);
  return details;
}

function badge(word, tone) {
  const french = verdictInFrench(word);
  const tag = stateTag(toneState(tone), french);
  if (french !== word) tag.title = `Rendu par l’outil : ${word}`;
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
    box.append(say(el('p', severe ? 'banner' : 'hint'), String(warning.message)));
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
    if (shown.reason) span.title = phraseInFrench(shown.reason) ?? shown.reason;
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
      td.append(externalLink(label, href));
    } else {
      td.textContent = label;
    }
    td.dataset.sort = label;
  } else if (column.kind === 'badge') {
    td.append(badge(text(raw) || 'UNKNOWN', text(row[column.toneKey])));
    td.dataset.sort = text(raw);
  } else {
    say(td, text(raw) || ABSENT);
    if (td.textContent.length > 40) td.className = 'long';
  }
  return td;
}

/**
 * Aperçu sécurisé d'un diagramme Mermaid (ex. ARCH-DIFF) : aucun innerHTML, aucun script, tout
 * passe par textContent et éléments DOM/SVG natifs (compatible CSP strict).
 */
function mermaidDiagram(caption, source, note) {
  if (!source || !source.trim()) return null;
  const figure = el('figure', 'a2ui-mermaid');
  const head = el('div', 'a2ui-mermaid-head');
  if (caption) head.append(el('figcaption', 'a2ui-caption', caption));
  const controls = el('div', 'a2ui-mermaid-controls');
  const zoomBtn = el('button', 'ghost', 'Agrandir');
  zoomBtn.type = 'button';
  zoomBtn.addEventListener('click', () => {
    const zoomed = figure.dataset.zoomed === 'true';
    figure.dataset.zoomed = String(!zoomed);
    zoomBtn.textContent = zoomed ? 'Agrandir' : 'Réduire';
  });
  const copyBtn = el('button', 'ghost', 'Copier Mermaid');
  copyBtn.type = 'button';
  copyBtn.addEventListener('click', async () => {
    try {
      await navigator.clipboard?.writeText(source);
      copyBtn.textContent = 'Copié';
      setTimeout(() => { copyBtn.textContent = 'Copier Mermaid'; }, 1500);
    } catch {
      copyBtn.textContent = 'Copie impossible';
    }
  });
  controls.append(zoomBtn, copyBtn);
  head.append(controls);
  figure.append(head);

  const parsed = parseMermaidDiff(source);
  if (parsed.nodes.length && parsed.edges.length) {
    figure.append(mermaidSvg(parsed));
  } else if (parsed.nodes.length) {
    const list = el('ul', 'a2ui-mermaid-nodes');
    for (const node of parsed.nodes.slice(0, 60)) {
      const item = el('li', `a2ui-mermaid-node a2ui-mermaid-${node.kind}`);
      item.append(el('span', 'a2ui-mermaid-tag', node.kindLabel), el('span', null, node.label));
      list.append(item);
    }
    figure.append(list);
  }
  const details = el('details', 'a2ui-values');
  details.append(el('summary', null, 'Source Mermaid'));
  const pre = el('pre', 'a2ui-mermaid-source');
  pre.append(el('code', null, source));
  details.append(pre);
  figure.append(details);
  if (note) figure.append(el('p', 'hint', note));
  return figure;
}

const SVG_NS = 'http://www.w3.org/2000/svg';

function svgEl(tag, attrs = {}, content = null) {
  const node = document.createElementNS(SVG_NS, tag);
  for (const [key, val] of Object.entries(attrs)) node.setAttribute(key, String(val));
  if (content !== null) node.textContent = String(content);
  return node;
}

/** Rendu SVG pur en couches `flowchart LR` (zéro innerHTML, zéro script, 100 % compatible CSP). */
function mermaidSvg({ nodes, edges }) {
  const shown = nodes.slice(0, 40);
  const BOX_W = 168;
  const BOX_H = 44;
  const GAP_X = 56;
  const GAP_Y = 20;
  const PAD = 16;
  const coords = new Map();
  let maxCol = 0;
  let maxRow = 0;
  for (const n of shown) {
    maxCol = Math.max(maxCol, n.col);
    maxRow = Math.max(maxRow, n.row);
    coords.set(n.id, { x: PAD + n.col * (BOX_W + GAP_X), y: PAD + n.row * (BOX_H + GAP_Y), node: n });
  }
  const width = PAD * 2 + (maxCol + 1) * BOX_W + maxCol * GAP_X;
  const height = PAD * 2 + (maxRow + 1) * BOX_H + maxRow * GAP_Y;
  const svg = svgEl('svg', { class: 'a2ui-mermaid-svg', viewBox: `0 0 ${width} ${height}`, role: 'img',
    'aria-label': `Diagramme diff (${shown.length} nœuds, ${edges.length} arêtes)` });
  const defs = svgEl('defs');
  const marker = svgEl('marker', { id: 'kex-arrow', viewBox: '0 0 10 10', refX: 9, refY: 5, markerWidth: 6, markerHeight: 6, orient: 'auto-start-reverse' });
  marker.append(svgEl('path', { d: 'M 0 1 L 10 5 L 0 9 z', class: 'a2ui-mermaid-arrow' }));
  defs.append(marker);
  svg.append(defs);

  for (const edge of edges.slice(0, 80)) {
    const a = coords.get(edge.from);
    const b = coords.get(edge.to);
    if (!a || !b) continue;
    const x1 = a.x + BOX_W;
    const y1 = a.y + BOX_H / 2;
    const x2 = b.x;
    const y2 = b.y + BOX_H / 2;
    svg.append(svgEl('line', { x1, y1, x2, y2, class: 'a2ui-mermaid-edge', 'marker-end': 'url(#kex-arrow)' }));
    if (edge.label) {
      svg.append(svgEl('text', { x: (x1 + x2) / 2, y: (y1 + y2) / 2 - 4, class: 'a2ui-mermaid-edge-label', 'text-anchor': 'middle' },
        edge.label.length > 22 ? `${edge.label.slice(0, 21)}…` : edge.label));
    }
  }
  for (const { x, y, node } of coords.values()) {
    const g = svgEl('g', { class: `a2ui-mermaid-box a2ui-mermaid-${node.kind}` });
    g.append(svgEl('rect', { x, y, width: BOX_W, height: BOX_H, rx: 8, ry: 8 }));
    const label = node.label.length > 22 ? `${node.label.slice(0, 21)}…` : node.label;
    g.append(svgEl('text', { x: x + BOX_W / 2, y: y + 19, class: 'a2ui-mermaid-label', 'text-anchor': 'middle' }, label));
    g.append(svgEl('text', { x: x + BOX_W / 2, y: y + 34, class: 'a2ui-mermaid-sub', 'text-anchor': 'middle' }, node.kindLabel));
    svg.append(g);
  }
  const scroll = el('div', 'scroll-x');
  scroll.append(svg);
  return scroll;
}
