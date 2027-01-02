// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// A2UI 1.0, la partie qui ne touche pas au DOM : appliquer les messages à une surface, résoudre
// les liaisons, mettre en forme une mesure. Testée sous Node (src/test/frontend/a2ui-model.mjs) :
// ce module n'importe donc aucun module d'interface.
//
// Un sous-ensemble délibéré du protocole : les composants des deux catalogues que l'agent emploie,
// les liaisons `@path`, aucune fonction (`@call`), et pour seules actions les événements de la liste
// blanche `ACTIONS`. Ce qui sort de ce sous-ensemble est refusé avec une erreur nommée, jamais deviné.

export const A2UI_VERSION = '1.0';
export const BASIC_CATALOG = 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json';
export const KEX_CATALOG = 'https://github.com/devdownin/Kex-anHarness/a2ui/catalogs/kex/v1/catalog.json';

/** Ce que cette console sait dessiner, catalogue par catalogue. */
export const SUPPORTED_COMPONENTS = Object.freeze({
  [BASIC_CATALOG]: Object.freeze(['Text', 'Row', 'Column', 'Card', 'Button']),
  [KEX_CATALOG]: Object.freeze(['Title', 'StatusBadge', 'MeasuredValue', 'CoverageBanner', 'DataTable',
    'HopTimeline', 'TimeSeries', 'ExternalLink', 'Freshness', 'MermaidDiagram']),
});

/**
 * Les seuls événements qu'un bouton peut envoyer, tous en lecture seule côté serveur. Le serveur
 * refuse de toute façon ce qu'il n'a pas offert ; la console, elle, ne dessine pas un bouton dont
 * elle ne saurait pas dire ce qu'il fait.
 */
export const ACTIONS = Object.freeze(['refresh', 'resume']);

/**
 * Les événements qu'un bouton traite sans le serveur : ils ouvrent une adresse de la console et
 * n'envoient rien. Un lien, pas une action — d'où leur rendu en `<a>`.
 */
export const NAVIGATIONS = Object.freeze(['open_decision', 'open_ontology_review']);

// L'identifiant vient du résultat d'un outil du serveur ; un caractère de plus et l'adresse cesse
// d'être celle d'une décision.
const DECISION_ID = /^[A-Za-z0-9._:-]{1,128}$/;
const ONTOLOGY_PAIR_ID = /^AMB-[0-9]{1,6}$/;

/** L'adresse qu'ouvre une navigation, ou null si son contexte ne la permet pas. */
export function navigationHref(name, context) {
  if (name === 'open_decision') {
    const id = context?.decisionId;
    return typeof id === 'string' && DECISION_ID.test(id) ? `/#/decisions?decision=${encodeURIComponent(id)}` : null;
  }
  if (name === 'open_ontology_review') {
    const pairId = context?.pairId;
    return typeof pairId === 'string' && ONTOLOGY_PAIR_ID.test(pairId)
      ? `/app/#/approvals?ontologyPair=${encodeURIComponent(pairId)}` : null;
  }
  return null;
}

/** Le relais des livrables Argos Architect (AuditReportLinks.RELAY_PATH). */
export const AUDIT_RELAY = '/api/agent/ui/audit-reports/';

/**
 * L'adresse d'une cellule « link », ou null. Seuls http et https s'ouvrent : un `javascript:` ou un
 * `data:` glissé dans un résultat d'outil resterait du texte. Le serveur construit déjà l'adresse depuis
 * sa configuration ; cette garde ne s'en remet pas à lui. Seul relatif admis : le relais d’Argos Supervisor.
 */
export function externalHref(candidate) {
  if (typeof candidate !== 'string' || !candidate || candidate.length > 2048) return null;
  // Un seul chemin relatif est admis : le relais d’Argos Supervisor, sous son préfixe exact. Un chemin
  // quelconque ne l'est pas — « //hôte », « /\\hôte » ou une tabulation glissée mènent ailleurs.
  if (candidate.startsWith('/')) {
    return candidate.startsWith(AUDIT_RELAY) && /^[\x21-\x7e]+$/.test(candidate) && !candidate.includes('\\')
      ? candidate : null;
  }
  let url;
  try {
    url = new URL(candidate);
  } catch {
    return null;
  }
  return url.protocol === 'http:' || url.protocol === 'https:' ? url.href : null;
}

const MESSAGE_TYPES = ['createSurface', 'updateComponents', 'updateDataModel', 'deleteSurface'];
// UAX #31, comme l'exige la spécification pour un identifiant de composant.
const COMPONENT_ID = /^[\p{XID_Start}_][\p{XID_Continue}]*$/u;
const FORBIDDEN_SEGMENTS = new Set(['__proto__', 'prototype', 'constructor']);

/** Les surfaces d'une page, par identifiant. */
export function createStore() {
  return new Map();
}

function error(code, message, surfaceId) {
  return { code, message, surfaceId: surfaceId ?? null };
}

/**
 * Applique un message à la page. Rend la liste des erreurs, vide si tout s'est appliqué : une
 * erreur n'interrompt que le message fautif, comme le prévoit le rendu progressif du protocole.
 */
export function apply(store, message) {
  if (!message || typeof message !== 'object' || Array.isArray(message)) {
    return [error('VALIDATION_ERROR', 'Message A2UI illisible')];
  }
  if (message.version !== A2UI_VERSION) {
    return [error('VALIDATION_ERROR', `Version A2UI non prise en charge : ${message.version ?? 'absente'}`)];
  }
  const types = Object.keys(message).filter((key) => key !== 'version');
  if (types.length !== 1) return [error('VALIDATION_ERROR', 'Un message A2UI porte un et un seul type')];
  const [type] = types;
  const body = message[type];
  if (!MESSAGE_TYPES.includes(type)) return [error('VALIDATION_ERROR', `Type de message non pris en charge : ${type}`)];
  if (!body || typeof body !== 'object' || typeof body.surfaceId !== 'string' || !body.surfaceId) {
    return [error('VALIDATION_ERROR', `${type} sans surfaceId`)];
  }
  const id = body.surfaceId;
  if (type === 'createSurface') {
    if (store.has(id)) return [error('INTEGRITY_ERROR', 'Surface déjà créée', id)];
    store.set(id, { id, catalogId: body.catalogId ?? null, components: new Map(), dataModel: {} });
    const errors = [];
    if (body.dataModel !== undefined) errors.push(...setData(store.get(id), '/', body.dataModel));
    if (body.components !== undefined) errors.push(...putComponents(store.get(id), body.components));
    return errors;
  }
  const surface = store.get(id);
  if (!surface) return [error('INTEGRITY_ERROR', 'Surface inconnue', id)];
  if (type === 'deleteSurface') {
    store.delete(id);
    return [];
  }
  if (type === 'updateComponents') return putComponents(surface, body.components);
  return setData(surface, body.path ?? '/', body.value);
}

function putComponents(surface, components) {
  if (!Array.isArray(components)) return [error('VALIDATION_ERROR', 'components n’est pas une liste', surface.id)];
  const errors = [];
  for (const component of components) {
    if (!component || typeof component.id !== 'string' || !COMPONENT_ID.test(component.id)
        || typeof component.component !== 'string') {
      errors.push(error('VALIDATION_ERROR', `Composant mal formé : ${component?.id ?? '?'}`, surface.id));
      continue;
    }
    surface.components.set(component.id, component);
  }
  return errors;
}

function setData(surface, pointer, value) {
  if (pointer === '/' || pointer === '') {
    // Remplacer tout le modèle par autre chose qu'un objet le rendrait inadressable.
    if (value === null || typeof value !== 'object' || Array.isArray(value)) {
      return [error('VALIDATION_ERROR', 'Le modèle de données est un objet', surface.id)];
    }
    surface.dataModel = structuredClone(value);
    return [];
  }
  const segments = parsePointer(pointer);
  if (!segments) return [error('VALIDATION_ERROR', `Pointeur JSON invalide : ${pointer}`, surface.id)];
  // Un message écrit dans le modèle : `/__proto__/x` modifierait le prototype de tous les objets.
  if (segments.some((segment) => FORBIDDEN_SEGMENTS.has(segment))) {
    return [error('VALIDATION_ERROR', `Pointeur JSON refusé : ${pointer}`, surface.id)];
  }
  let node = surface.dataModel;
  for (const segment of segments.slice(0, -1)) {
    if (node[segment] === null || typeof node[segment] !== 'object') node[segment] = {};
    node = node[segment];
  }
  const last = segments.at(-1);
  if (value === null) delete node[last];
  else node[last] = structuredClone(value);
  return [];
}

/** RFC 6901 : `~1` vaut `/`, `~0` vaut `~`, dans cet ordre. */
export function parsePointer(pointer) {
  if (typeof pointer !== 'string' || !pointer.startsWith('/')) return null;
  return pointer.slice(1).split('/').map((part) => part.replaceAll('~1', '/').replaceAll('~0', '~'));
}

/**
 * La valeur à un chemin. Absolu, il part de la racine ; relatif, il part de la portée d'un modèle
 * (`/details/0`) — c'est ainsi qu'une ligne d'un gabarit lit ses propres champs.
 */
export function resolvePath(dataModel, path, scope = '') {
  if (typeof path !== 'string') return undefined;
  const pointer = path.startsWith('/') ? path : `${scope}/${path}`;
  if (pointer === '/') return dataModel;
  const segments = parsePointer(pointer);
  if (!segments) return undefined;
  let node = dataModel;
  for (const segment of segments) {
    if (node === null || typeof node !== 'object' || !Object.hasOwn(node, segment)) return undefined;
    node = node[segment];
  }
  return node;
}

/** Une valeur littérale, ou liée par `{"@path": …}`. Une fonction (`@call`) n'est pas prise en charge. */
export function resolveDynamic(value, dataModel, scope = '') {
  if (value && typeof value === 'object' && !Array.isArray(value)) {
    if (Object.hasOwn(value, '@path')) return resolvePath(dataModel, value['@path'], scope);
    if (Object.hasOwn(value, '@call')) return undefined;
  }
  return value;
}

/** Le catalogue d'un composant : le sien s'il le nomme, celui de la surface sinon — sans repli. */
export function catalogOf(component, surface) {
  return component['@catalogId'] ?? surface.catalogId ?? null;
}

export function isSupported(component, surface) {
  return SUPPORTED_COMPONENTS[catalogOf(component, surface)]?.includes(component.component) ?? false;
}

export const formatCount = (value) => Number(value).toLocaleString('fr-FR');

/**
 * Une valeur de courbe : trois chiffres significatifs sous 1, sinon l'écriture habituelle. Un taux de
 * 0,0004 arrondi à trois décimales s'afficherait « 0 », soit une mesure qui n'a pas été faite.
 */
export function formatMagnitude(value) {
  const number = Number(value);
  return number !== 0 && Math.abs(number) < 1
    ? number.toLocaleString('fr-FR', { maximumSignificantDigits: 3 }) : formatCount(number);
}

/** Un instant sur l'axe d'une courbe, à la minute, heure locale. */
export function formatAxis(millis) {
  const date = new Date(typeof millis === 'number' ? millis : Number.NaN);
  if (Number.isNaN(date.getTime())) return '—';
  return date.toLocaleString('fr-FR', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' });
}

const finite = (value) => typeof value === 'number' && Number.isFinite(value);

/**
 * Ce qu'une courbe trace, ou null quand il n'y a aucun point mesuré. Les points sans valeur sont
 * gardés, à `null` : la ligne s'y interrompt. `domain` cadre l'axe — une série plate reste au milieu, des
 * barres partent toujours de zéro, faute de quoi leur hauteur ne voudrait rien dire.
 */
export function timeSeries(rawSeries, rawBand, mark) {
  const series = (Array.isArray(rawSeries) ? rawSeries : []).filter((entry) => entry && Array.isArray(entry.points))
    .map((entry) => ({
      label: String(entry.label ?? ''), projected: entry.style === 'projected',
      points: entry.points.filter((point) => finite(point?.at))
        .map((point) => ({ at: point.at, value: finite(point.value) ? point.value : null }))
        .sort((left, right) => left.at - right.at),
    }));
  const band = (Array.isArray(rawBand) ? rawBand : []).filter((point) =>
    finite(point?.at) && finite(point.low) && finite(point.high)).sort((left, right) => left.at - right.at);
  const all = series.flatMap((entry) => entry.points);
  const measured = all.filter((point) => point.value !== null);
  if (!measured.length) return null;
  let min = Infinity; let max = -Infinity; let start = Infinity; let end = -Infinity;
  for (const value of [...measured.map((point) => point.value), ...band.flatMap((point) => [point.low, point.high])]) {
    min = Math.min(min, value); max = Math.max(max, value);
  }
  for (const at of [...all, ...band].map((point) => point.at)) { start = Math.min(start, at); end = Math.max(end, at); }
  if (mark === 'bar') { min = Math.min(0, min); max = Math.max(0, max); }
  if (min === max) {
    const margin = Math.abs(min) || 1;
    if (mark === 'bar') max = 1; else { min -= margin; max += margin; }
  }
  return { series, band, domain: { min, max, start, end } };
}

/** Une durée lisible : « 850 ms », « 42 s », « 3 min 12 s », « 2 h 5 min ». */
export function formatDuration(millis) {
  const ms = Number(millis);
  if (!Number.isFinite(ms)) return '—';
  if (Math.abs(ms) < 1000) return `${Math.round(ms)} ms`;
  const seconds = Math.round(ms / 1000);
  if (seconds < 60) return `${seconds} s`;
  const minutes = Math.floor(seconds / 60);
  if (minutes < 60) return seconds % 60 ? `${minutes} min ${seconds % 60} s` : `${minutes} min`;
  const hours = Math.floor(minutes / 60);
  return minutes % 60 ? `${hours} h ${minutes % 60} min` : `${hours} h`;
}

/**
 * Une mesure telle qu'elle s'affiche. Non mesurée — ou illisible —, elle dit « non mesuré » et
 * pourquoi, sans clé de tri : triée comme un zéro, elle se rangerait parmi les groupes à jour.
 */
export function measuredDisplay(candidate, format = 'number', unit = '') {
  const valid = candidate && typeof candidate === 'object' && candidate.measured === true
    && typeof candidate.value === 'number' && Number.isFinite(candidate.value);
  if (!valid) {
    const reason = candidate && typeof candidate === 'object' && candidate.measured === false && candidate.reason
      ? String(candidate.reason) : 'aucune mesure lisible dans le résultat';
    return { measured: false, text: 'non mesuré', reason, sort: null };
  }
  const text = format === 'duration' ? formatDuration(candidate.value)
    : format === 'timestamp' ? formatTimestamp(candidate.value) ?? '—'
      : `${formatCount(candidate.value)}${unit ? ` ${unit}` : ''}`;
  return { measured: true, text, reason: null, sort: String(candidate.value) };
}

/**
 * Le nom de l'événement qu'un bouton déclenche, ou null. Une fonction (`functionCall`) n'est pas
 * prise en charge, un événement hors de la liste blanche non plus.
 */
export function eventAction(component) {
  const action = component?.action;
  if (!action || typeof action !== 'object' || Object.hasOwn(action, 'functionCall')) return null;
  const name = action.event?.name;
  return typeof name === 'string' && (ACTIONS.includes(name) || NAVIGATIONS.includes(name)) ? name : null;
}

/**
 * Le message `action` A2UI 1.0 que la console envoie au serveur. Son `context` reste vide : l'appel
 * relancé est celui que le serveur a retenu, et rien de ce que la page joindrait n'y entre.
 */
export function actionMessage(surfaceId, name, sourceComponentId, now = new Date()) {
  return {
    version: A2UI_VERSION,
    action: { name, surfaceId, sourceComponentId, timestamp: now.toISOString(), context: {} },
  };
}

/**
 * Remplace une vue par sa version rafraîchie dans une transcription. Rend la transcription neuve,
 * ou null quand la vue n'y est pas — la transcription n'est alors pas réécrite.
 */
export function replaceSurface(turns, previousId, next) {
  let found = false;
  const updated = (Array.isArray(turns) ? turns : []).map((turn) => {
    if (!Array.isArray(turn?.surfaces)) return turn;
    const surfaces = turn.surfaces.map((surface) => {
      if (surface?.surfaceId !== previousId) return surface;
      found = true;
      return next;
    });
    return { ...turn, surfaces };
  });
  return found ? updated : null;
}

/** Un instant d'un message Kafka (millisecondes), au jour près et à la milliseconde, heure locale. */
export function formatTimestamp(millis) {
  const date = new Date(typeof millis === 'number' ? millis : Number.NaN);
  if (Number.isNaN(date.getTime())) return null;
  return date.toLocaleString('fr-FR', {
    day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', fractionalSecondDigits: 3,
  });
}

/** L'heure d'un relevé (ISO 8601), heure locale, ou null si illisible. */
export function formatClock(iso) {
  const date = new Date(typeof iso === 'string' ? iso : Number.NaN);
  if (Number.isNaN(date.getTime())) return null;
  return date.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
}

/** La tonalité d'un verdict, traduite en état de la console ; inconnue, elle se lit inconnue. */
const TONE_STATES = { ok: 'OK', info: 'RUNNING', warning: 'WARNING', danger: 'ERROR', unknown: 'UNKNOWN' };
export const toneState = (tone) => TONE_STATES[tone] ?? 'UNKNOWN';

const MERMAID_KEYWORDS = new Set(['flowchart', 'graph', 'classDef', 'subgraph', 'end', 'style', 'linkStyle']);
const MERMAID_KIND_LABELS = { added: 'Ajouté', removed: 'Retiré', changed: 'Modifié', neutral: 'Inchangé' };

/**
 * Analyse déterministe d'un diagramme Mermaid `flowchart LR` (ex. ARCH-DIFF) en nœuds typés
 * (`added` / `removed` / `changed` / `neutral`), arêtes orientées et colonnes topologiques.
 * Pure logique sans DOM, testable sous Node et rendue sans `innerHTML`.
 */
export function parseMermaidDiff(source) {
  if (typeof source !== 'string' || !source.trim()) return { nodes: [], edges: [] };
  const classes = new Map();
  const labels = new Map();
  const edges = [];

  const registerNode = (token) => {
    const m = /^([A-Za-z0-9_]+)(?:\["([^"]+)"\]|\[([^\]]+)\]|\("([^"]+)"\)|\(([^)]+)\))?(?::::(added|removed|changed))?$/.exec(token.trim());
    if (!m || MERMAID_KEYWORDS.has(m[1])) return null;
    const id = m[1];
    const label = m[2] || m[3] || m[4] || m[5];
    if (label || !labels.has(id)) labels.set(id, label || labels.get(id) || id);
    if (m[6]) classes.set(id, m[6]);
    return id;
  };

  for (const raw of source.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith('%%')) continue;
    const classMatch = /^class\s+([A-Za-z0-9_,-]+)\s+(added|removed|changed)\b/.exec(line);
    if (classMatch) {
      for (const id of classMatch[1].split(',')) classes.set(id.trim(), classMatch[2]);
      continue;
    }
    const edgeMatch = /^(.+?)\s+(?:-->|-.->|==>)(?:\|([^|]+)\|)?\s+(.+?)$/.exec(line);
    if (edgeMatch) {
      const from = registerNode(edgeMatch[1]);
      const to = registerNode(edgeMatch[3]);
      if (from && to) edges.push({ from, to, label: edgeMatch[2]?.trim() || '' });
      continue;
    }
    registerNode(line);
  }

  // Placement topologique simple (gauche -> droite) pour `flowchart LR`.
  const col = new Map([...labels.keys()].map((id) => [id, 0]));
  for (let pass = 0; pass < Math.min(labels.size, 12); pass++) {
    let changed = false;
    for (const edge of edges) {
      const next = (col.get(edge.from) ?? 0) + 1;
      if (next > (col.get(edge.to) ?? 0)) { col.set(edge.to, next); changed = true; }
    }
    if (!changed) break;
  }
  const rowCounts = new Map();
  const nodes = [];
  for (const [id, label] of labels.entries()) {
    const c = col.get(id) ?? 0;
    const r = rowCounts.get(c) ?? 0;
    rowCounts.set(c, r + 1);
    const kind = classes.get(id) ?? 'neutral';
    nodes.push({ id, label, kind, kindLabel: MERMAID_KIND_LABELS[kind] ?? 'Inchangé', col: c, row: r });
  }
  return { nodes, edges };
}
