// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Vue technique du cluster : topics, puis les groupes qui les lisent et leur retard. Second
// niveau délibérément — le tableau de bord métier n'a pas à en être saturé.

import { clusterVerdict, coverageSentence, measured as measuredValue } from './vocabulary.js';
import { $, ago, api, el, drawerOpen, empty, errorState, freshnessTag, openDrawer, params, registerDrawer, render, setDrawerParam, sortable, stateTag } from './core.js';
import * as sqlAssist from './kafka-sql-assist.js';
import { readingFacts, topicMissing } from './kafka-reading.js';
import * as topology from './topology.js';
import { buildFlowGraph } from './flow-graph.js';
import { flowMap } from './flow-map.js';
import { groupRows } from './kafka-names.js';
import { catchUpPanel } from './catch-up.js';

export const sqlPanel = sqlAssist.panel;

const BASE = '/api/agent/kafka';
registerDrawer('topic', (topic) => openTopic(topic, false, params().get('groupe')), ['groupe']);

// Rebuts et topics observés, retenus du dernier relevé : la DLQ se diagnostique contre une source
// choisie parmi eux, jamais devinée d'après son nom.
let observed = [];

// Les verdicts viennent de l'outil. On les traduit pour l'écran, on ne les recalcule pas : c'est
// lui qui sait qu'un retard sans membre assigné ne se résorbera pas de lui-même.
const VERDICTS = {
  CAUGHT_UP: { state: 'OK', label: 'À jour' },
  BEHIND: { state: 'WARNING', label: 'En retard' },
  STALLED: { state: 'ERROR', label: 'À l’arrêt' },
  NOT_MEASURED: { state: 'UNKNOWN', label: 'Non mesuré' },
};

const verdict = (value) => VERDICTS[value] || { state: 'UNKNOWN', label: value || 'Inconnu' };

/**
 * Une mesure absente n'est pas zéro. Zéro affirme « rattrapé » ou « aucun échec » ; une mesure
 * absente n'affirme rien, et les confondre fait lire un consumer à l'arrêt comme un consumer à jour.
 */
function measured(value, format = (raw) => String(raw)) {
  if (!value || !value.measured) {
    const node = el('span', 'unmeasured', 'non mesuré');
    node.title = value?.reason || 'Aucune mesure rendue';
    return node;
  }
  return el('span', 'mono', format(value.value));
}

/**
 * La cellule porte la valeur brute quand l'affiché ne se trie pas — « il y a 4 min », un nombre à
 * espaces fines. Une mesure absente n'en porte aucune : triée comme un zéro, elle se rangerait
 * parmi les topics vides, ce que cette vue existe précisément pour éviter.
 */
function measuredCell(value, format) {
  const cell = el('td');
  cell.append(measured(value, format));
  if (value?.measured) cell.dataset.sort = String(value.value);
  return cell;
}

const counted = (raw) => Number(raw).toLocaleString('fr-FR');

function lagDuration(millis) {
  const seconds = Math.round(Number(millis) / 1000);
  if (seconds < 60) return `${seconds} s`;
  const minutes = Math.floor(seconds / 60);
  return minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

/** Une vue vide dit toujours pourquoi : sans motif, elle se lirait « aucun topic ». */
function unavailable(reason) {
  return empty('Vue technique indisponible.', reason);
}

function coverageNote(coverage) {
  const sentence = coverageSentence(coverage);
  if (!sentence) return null;
  return el('p', sentence.tone === 'unknown' ? 'hint' : 'banner', sentence.text);
}

export async function topics() {
  await render($('#kafka-topics'), () => readTopics({ fresh: true }), (data) => {
    sqlAssist.setObservedTopics(data?.topics || []);
    observed = data?.topics || [];
    if (data.unavailable) return unavailable(data.unavailable);
    if (!data.topics.length) {
      return empty('Aucun topic rendu par l’outil.', 'Le relevé a abouti, la liste est vide.');
    }

    const wrap = el('div');
    wrap.append(freshnessTag(data.observedAt || data.measuredAt || new Date().toISOString(),
      'Relevé Kafka', 45_000));
    const note = coverageNote(data.coverage);
    if (note) wrap.append(note);
    data.warnings?.forEach((warning) => wrap.append(el('p', 'hint', warning)));
    if (data.truncated) {
      wrap.append(el('p', 'hint', 'Réponse tronquée par le serveur : la liste n’est pas complète.'));
    }

    const table = el('table', 'grid');
    const head = el('thead');
    const headRow = el('tr');
    ['Topic', 'Partitions', 'Enregistrements', 'Dernière activité', ''].forEach((label) =>
      headRow.append(el('th', null, label)));
    head.append(headRow);
    table.append(head);

    const body = el('tbody');
    for (const topic of data.topics) {
      const line = el('tr');
      const name = el('td', 'strong');
      name.append(el('span', 'mono', topic.name));
      if (topic.deadLetter) name.append(stateTag('WARNING', 'Rebut'));
      line.append(name);
      line.append(el('td', 'mono', topic.partitions));

      line.append(measuredCell(topic.records, counted));
      line.append(measuredCell(topic.lastActivityMs,
        (raw) => ago(new Date(Number(raw)).toISOString())));

      const actions = el('td');
      const inspect = el('button', 'ghost', 'Flux');
      inspect.type = 'button';
      // Répété une fois par ligne : sans libellé, un lecteur d'écran n'entend qu'« Flux ».
      inspect.setAttribute('aria-label', `Flux du topic ${topic.name}`);
      inspect.addEventListener('click', () => openTopic(topic.name, true));
      actions.append(inspect);
      line.append(actions);
      body.append(line);
    }
    table.append(body);

    const scroll = el('div', 'scroll-x');
    scroll.append(sortable(table));
    wrap.append(scroll);
    return wrap;
  });
}

/* ── Santé du cluster ───────────────────────────────────────────────── */

const PARTITION_ISSUES = [
  ['offlinePartitions', 'Partitions hors ligne'],
  ['underReplicatedPartitions', 'Sous-répliquées'],
  ['partitionsBelowMinIsr', 'Sous le min ISR'],
];

function clusterFigure(label, candidate, issue = null) {
  const value = measuredValue(candidate);
  const item = el('div', 'cluster-figure');
  const number = el('strong', value.value === null ? 'unmeasured' : 'mono', value.value === null ? 'non mesuré' : value.value);
  if (value.value === null) number.title = value.reason;
  else if (issue?.topics?.length) {
    number.title = `Topics : ${issue.topics.join(', ')}${issue.topicsTruncated ? '…' : ''}`;
  }
  if (value.value > 0 && issue) item.dataset.state = 'ERROR';
  item.append(number, el('span', 'label', label));
  return item;
}

/** Bandeau compact : brokers et partitions à problème, tels que `kex_cluster_health` les rend. */
export async function clusterHealthBand(selector) {
  const host = $(selector);
  if (!host) return;
  await render(host, () => api(`${BASE}/cluster`), (reading) => {
    const band = el('div', 'cluster-band');
    if (reading.unavailable) {
      band.dataset.state = 'UNKNOWN';
      band.append(stateTag('UNKNOWN', 'Santé du cluster non lue'), el('span', 'hint', reading.unavailable));
      return band;
    }
    const data = reading.data || {};
    const [state, label] = clusterVerdict(data.verdict);
    band.dataset.state = state;
    const head = el('div', 'cluster-band-head');
    head.append(stateTag(state, label));
    if (data.explanation) head.append(el('span', 'hint', data.explanation));
    band.append(head);
    const figures = el('div', 'cluster-figures');
    const online = clusterFigure('Brokers en ligne', data.brokersOnline);
    const expected = measuredValue(data.brokersExpected);
    if (expected.value !== null) online.querySelector('.label').textContent = `Brokers en ligne sur ${expected.value}`;
    figures.append(online);
    PARTITION_ISSUES.forEach(([key, text]) => figures.append(clusterFigure(text, data[key]?.partitions, data[key])));
    band.append(figures);
    const note = coverageNote(reading.coverage);
    if (note && reading.coverage?.stopReason !== 'NOT_REPORTED') band.append(note);
    return band;
  });
}

/* ── Carte des flux ────────────────────────────────────────────────── */

// Une lecture de lag est un appel MCP par topic : la carte en fait au plus douze, et les garde une
// minute, pour qu'un sondage toutes les quinze secondes ne devienne pas douze appels de plus.
const MAX_LAG_READS = 12;
const LAG_TTL_MS = 60_000;
const lagCache = new Map();

function cachedLag(topic) {
  const hit = lagCache.get(topic);
  if (hit && Date.now() - hit.at < LAG_TTL_MS) return hit.promise;
  const promise = api(`${BASE}/topics/${encodeURIComponent(topic)}/lag`).catch(() => null);
  lagCache.set(topic, { at: Date.now(), promise });
  return promise;
}

let topicsRead = null;
// La liste des topics relit toujours le broker (un « Actualiser » explicite doit le toucher) ; la
// carte des flux, chargée dans le même geste, réutilise cette lecture au lieu d'en faire une seconde.
function readTopics({ fresh = false } = {}) {
  if (!fresh && topicsRead && Date.now() - topicsRead.at < 5_000) return topicsRead.promise;
  const promise = api(`${BASE}/topics`);
  topicsRead = { at: Date.now(), promise };
  return promise;
}

const settle = (promise) => promise.then((value) => ({ value }), (error) => ({ error }));

async function readFlows() {
  const [topo, listed] = await Promise.all([settle(topology.load()), settle(readTopics())]);
  const declared = topo.value && !topo.value.disabled ? topo.value : null;
  const topics = listed.value && !listed.value.unavailable ? listed.value.topics : null;
  // Les topics déclarés d'abord, puis ceux que le broker montre hors des topics internes : c'est
  // l'ordre dans lequel une lecture de lag a le plus de chances de relier quelque chose.
  const candidates = [...new Set([
    ...(declared?.topics || []),
    ...(topics || []).map((topic) => topic.name).filter((name) => !name.startsWith('internal.') && !name.startsWith('_')),
  ])];
  const read = topics ? candidates.slice(0, MAX_LAG_READS) : [];
  const lags = Object.fromEntries(await Promise.all(read.map(async (topic) => [topic, await cachedLag(topic)])));
  return {
    topology: declared, topics, lags, topologyError: topo.error, topicsError: listed.error,
    topicsUnavailable: listed.value?.unavailable, read: read.length, candidates: candidates.length,
  };
}

async function loadFlowGraph() {
  const { topology: declared, topics, lags, ...rest } = await readFlows();
  return { ...rest, declared: Boolean(declared), graph: buildFlowGraph({ topology: declared, observed: topics, lags }) };
}

const NAMES_TTL_MS = 5 * 60_000;
const NAMES_RETRY_MS = 15_000;
let names = null;

/**
 * Les topics et les groupes connus du broker, pour la recherche globale et les liens des preuves. Un
 * nom change rarement : le relevé vaut cinq minutes. Un échec ne vaut que quinze secondes, et se dit
 * dans {@code problem} au lieu de passer pour un cluster vide.
 */
export function knownNames() {
  if (names && Date.now() - names.at < (names.failed ? NAMES_RETRY_MS : NAMES_TTL_MS)) return names.promise;
  const entry = { at: Date.now(), failed: false };
  entry.promise = readFlows().then((data) => {
    const problem = data.topicsUnavailable || data.topicsError?.message || null;
    const unread = Object.values(data.lags).filter((lag) => !lag || lag.unavailable).length;
    entry.failed = Boolean(problem) || (data.read > 0 && unread === data.read);
    return { topics: data.topics || [], groups: groupRows(data.lags), problem,
      read: data.read - unread, candidates: data.candidates };
  }).catch((error) => {
    entry.failed = true;
    return { topics: [], groups: [], problem: error.message, read: 0, candidates: 0 };
  });
  names = entry;
  return entry.promise;
}

export function topicHref(topic, group = null) {
  return `#/integrations?topic=${encodeURIComponent(topic)}${group ? `&groupe=${encodeURIComponent(group)}` : ''}`;
}

/** La carte des flux dans l'hôte donné ; {@code compact} pour le Centre d'opérations. */
export async function flowMapView(selector, { compact = false } = {}) {
  const host = $(selector);
  if (!host) return;
  await render(host, loadFlowGraph, (data) => {
    if (!data.graph.edges.length) {
      const reason = data.topicsUnavailable || data.topicsError?.message;
      return empty('Aucun flux à dessiner.', reason
        ? `Les topics n’ont pas pu être relevés : ${reason}.`
        : data.declared ? 'La topologie déclarée ne relie aucun topic, et aucun groupe n’a été observé.'
          : 'Aucune topologie déclarée (kex.agent.investigation.topology.services) et aucun groupe consommateur observé.');
    }
    const wrap = el('div', 'flow-map-panel');
    const facts = [];
    facts.push(data.declared ? 'topologie déclarée' : 'aucune topologie déclarée : seuls les liens observés sont dessinés');
    if (data.read) facts.push(`retard lu sur ${data.read} topic(s)${data.candidates > data.read ? ` sur ${data.candidates}` : ''}`);
    if (data.graph.unlinkedTopics.length) facts.push(`${data.graph.unlinkedTopics.length} topic(s) sans lien non dessiné(s)`);
    wrap.append(el('p', 'hint', `${facts.join(' · ')}.`));
    if (data.topologyError) wrap.append(el('p', 'banner', `Topologie illisible : ${data.topologyError.message}`));
    wrap.append(flowMap(data.graph, { compact, onOpen: (node) => {
      if (node.kind === 'topic') openTopic(node.name, true);
      else if ((node.kind === 'consumer' || node.kind === 'producer') && data.declared) topology.openService(node.name, true);
    } }));
    return wrap;
  });
}

/**
 * Le tiroir d'un topic se lit comme le flux : qui le produit, ce qu'il en est du topic, qui le lit
 * et avec quel retard, puis ce qui dépend de ces lecteurs. Quatre lectures indépendantes : l'échec
 * de l'une se dit à sa place sans emporter les autres.
 */
export async function openTopic(topic, updateUrl = false, group = null) {
  // L'adresse porte le topic ouvert : un lien partagé rouvre la même chaîne.
  if (updateUrl) setDrawerParam('topic', topic, { groupe: group });
  openDrawer(topic, el('p', 'state loading', 'Relevé du flux…'));
  const [lag, activity, declared] = await Promise.all([
    settle(api(`${BASE}/topics/${encodeURIComponent(topic)}/lag`)),
    settle(api(`${BASE}/topics/${encodeURIComponent(topic)}/activity`)),
    settle(topology.load(`/topics/${encodeURIComponent(topic)}`)),
  ]);
  // Refermé ou quitté par Retour pendant la lecture : la réponse ne reprend pas l'écran.
  if (!drawerOpen() || params().get('topic') !== topic || (params().get('groupe') || null) !== (group || null)) return;
  const panel = flowPanel(topic, { lag, activity, declared }, group);
  openDrawer(topic, panel);
  if (group) panel.querySelector('[data-focused]')?.scrollIntoView({ block: 'center' });
}

function stage(title, hint) {
  const section = el('section', 'flow-stage');
  section.append(el('h3', null, title));
  if (hint) section.append(el('p', 'hint', hint));
  return section;
}

function settled(result, retry, body) {
  if (result.error) return errorState(result.error, retry);
  return body(result.value);
}

function flowPanel(topic, { lag, activity, declared }, focusedGroup = null) {
  const wrap = el('div', 'flow-chain');
  const retry = () => openTopic(topic, false, focusedGroup);
  const topo = declared.error ? null : declared.value;

  const producers = stage('Producteurs', 'Kafka ne tient pas de registre de producteurs : seuls les déclarés sont connus.');
  if (declared.error) producers.append(errorState(declared.error, retry));
  else if (topo.disabled) producers.append(topology.disabledState());
  else if (!topo.producers?.length) producers.append(empty('Aucun producteur déclaré.', 'Ce n’est pas « personne ne produit » : rien n’a été déclaré.'));
  else producers.append(serviceList(topo.producers.map((item) => ({ name: item.service, origin: item.origin }))));
  wrap.append(producers);

  const middle = stage('Topic', null);
  if (topo && !topo.disabled) {
    middle.append(lagRow('Partitions', topo.partitions == null ? measured(null) : el('span', 'mono', topo.partitions)));
  }
  middle.append(settled(activity, retry, (data) => readingPanel(data, topic)));
  wrap.append(middle);

  const groups = stage('Groupes consommateurs', 'Verdicts rendus par l’outil, repris sans recalcul.');
  groups.append(settled(lag, retry, (data) => lagPanel(data, topo && !topo.disabled ? topo.consumers : null, focusedGroup)));
  wrap.append(groups);

  const downstream = stage('Services aval', 'Ce qui dépend des consommateurs, tel que déclaré.');
  if (declared.error) downstream.append(errorState(declared.error, retry));
  else if (topo.disabled) downstream.append(topology.disabledState());
  else downstream.append(downstreamList(topo.consumers || []));
  wrap.append(downstream);

  if (topo && !topo.disabled && topo.not_observed?.length) {
    const gaps = el('section', 'flow-stage flow-gaps');
    gaps.append(el('h3', null, 'Non observé'));
    const items = el('ul', 'compact-list');
    topo.not_observed.forEach((reason) => items.append(el('li', null, reason)));
    gaps.append(items);
    wrap.append(gaps);
  }

  if (observed.find((item) => item.name === topic)?.deadLetter) wrap.append(deadLetterStage(topic));

  let explorerBase = 'http://localhost:8080';
  try { explorerBase = localStorage.getItem('argos.explorer.url') || explorerBase; } catch { /* défaut local */ }
  const explorerLink = el('a', 'ghost', 'Ouvrir dans Argos Explorer ↗');
  explorerLink.href = `${explorerBase.replace(/\/+$/, '')}/topic/${encodeURIComponent(topic)}`;
  explorerLink.target = '_blank';
  explorerLink.rel = 'noopener noreferrer';
  wrap.append(explorerLink);
  return wrap;
}

function serviceList(rows) {
  const items = el('ul', 'flow-services');
  for (const row of rows) {
    const item = el('li');
    item.append(el('span', 'mono', row.name || 'service non déclaré'));
    item.append(topology.originTag(row.origin));
    items.append(item);
  }
  return items;
}

function downstreamList(consumers) {
  const rows = consumers.filter((consumer) => consumer.service);
  if (!rows.length) return empty('Aucun service consommateur déclaré.', 'Les groupes observés sans service déclaré restent anonymes.');
  const items = el('ul', 'flow-services');
  for (const consumer of rows) {
    const item = el('li');
    item.append(el('span', 'mono', consumer.service));
    item.append(topology.originTag(consumer.origin));
    const dependencies = consumer.downstream_dependencies || [];
    item.append(el('span', 'muted', dependencies.length
      ? `→ ${dependencies.join(', ')}` : 'aucune dépendance aval déclarée'));
    items.append(item);
  }
  return items;
}

/** Une lecture relayée : ses champs sous leur nom, sa couverture, rien de recalculé. */
function readingPanel(data, topic) {
  if (data.unavailable) return empty(`${data.tool || 'Lecture'} indisponible.`, data.unavailable);
  const wrap = el('div', 'reading');
  wrap.dataset.tool = data.tool || '';
  wrap.append(el('p', 'hint', `Relevé par ${data.tool}.`));
  const note = coverageNote(data.coverage);
  if (note) wrap.append(note);
  data.warnings?.forEach((warning) => wrap.append(el('p', 'hint', warning)));
  if (data.truncated) wrap.append(el('p', 'hint', 'Réponse tronquée par le serveur.'));
  if (topicMissing(data.data, topic)) {
    wrap.append(empty('Ce topic n’apparaît pas dans la réponse.', 'L’outil a répondu sans ligne pour lui : rien n’en est déduit.'));
    return wrap;
  }
  const facts = readingFacts(data.data, topic);
  if (!facts.length) wrap.append(el('p', 'muted', 'Réponse sans champ lisible.'));
  for (const fact of facts) {
    let value;
    if (fact.kind === 'measured') value = measured(fact);
    else if (fact.kind === 'absent') value = el('span', 'unmeasured', 'non rendu');
    else if (fact.kind === 'count') value = el('span', 'mono', `${fact.value} élément(s)`);
    else value = el('span', 'mono', fact.value);
    if (fact.kind === 'absent') value.title = 'Champ rendu nul par l’outil : ni zéro, ni vide';
    wrap.append(lagRow(fact.label, value));
  }
  return wrap;
}

/** La file d'erreurs se lit contre sa source, choisie par l'opérateur : son nom ne la désigne pas. */
function deadLetterStage(topic) {
  const section = stage('File d’erreurs', 'kex_dlq_diagnosis compare la file à son topic source. La source se choisit : '
    + 'la console ne la déduit pas du nom.');
  const form = el('form', 'inline-form');
  const label = el('label', null, 'Topic source');
  const select = el('select');
  select.id = 'dlq-source';
  label.htmlFor = 'dlq-source';
  select.append(el('option', null, '— choisir —'));
  select.firstChild.value = '';
  observed.filter((item) => !item.deadLetter && item.name !== topic).forEach((item) => {
    const option = el('option', null, item.name);
    option.value = item.name;
    select.append(option);
  });
  const submit = el('button', 'ghost', 'Diagnostiquer');
  submit.type = 'submit';
  const result = el('div', 'dlq-result');
  form.append(label, select, submit);
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!select.value) {
      result.replaceChildren(el('p', 'hint', 'Choisir le topic source avant de diagnostiquer.'));
      return;
    }
    result.replaceChildren(el('p', 'state loading', 'Diagnostic…'));
    try {
      const data = await api(`${BASE}/topics/${encodeURIComponent(topic)}/dlq?source=${encodeURIComponent(select.value)}`);
      result.replaceChildren(readingPanel(data, topic));
    } catch (error) {
      result.replaceChildren(errorState(error, () => form.requestSubmit()));
    }
  });
  section.append(form, result);
  return section;
}

function lagPanel(data, declaredConsumers = null, focusedGroup = null) {
  if (data.unavailable) return unavailable(data.unavailable);

  const wrap = el('div');
  wrap.append(freshnessTag(data.observedAt || data.measuredAt || new Date().toISOString(),
    'Groupes vérifiés', 45_000));
  const note = coverageNote(data.coverage);
  if (note) wrap.append(note);

  if (data.worstVerdict) {
    const summary = el('div', 'definition-row');
    summary.append(el('span', 'label', 'Pire verdict'));
    summary.append(stateTag(verdict(data.worstVerdict).state, verdict(data.worstVerdict).label));
    wrap.append(summary);
  }
  // L'écart entre examinés et existants est la part non regardée : la taire ferait lire une liste
  // courte comme une liste complète.
  if (data.groupsInCluster > data.groupsExamined) {
    wrap.append(el('p', 'hint',
      `${data.groupsExamined} groupe(s) relevé(s) sur ${data.groupsInCluster} dans le cluster.`));
  }

  if (!data.groups.length) {
    wrap.append(empty('Aucun groupe ne lit ce topic.', 'Parmi ceux qui ont été relevés.'));
    return wrap;
  }

  if (focusedGroup && !data.groups.some((group) => group.groupId === focusedGroup)) {
    wrap.append(el('p', 'banner', `Le groupe ${focusedGroup} n’apparaît pas dans ce relevé.`));
  }
  for (const group of data.groups) {
    const card = el('article', 'card');
    if (group.groupId === focusedGroup) card.dataset.focused = 'true';
    const mark = verdict(group.verdict);
    card.dataset.state = mark.state;
    const head = el('header');
    head.append(el('h3', 'mono', group.groupId));
    head.append(stateTag(mark.state, mark.label));
    card.append(head);
    // Le service derrière le groupe n'est connu que déclaré : Kafka ne le sait pas.
    const consumer = declaredConsumers?.find((row) => row.consumer_group === group.groupId);
    if (consumer) {
      const owner = el('p', 'flow-owner');
      owner.append(el('span', 'mono', consumer.service || 'service non déclaré'), topology.originTag(consumer.origin));
      card.append(owner);
    }

    if (group.error) {
      card.append(el('p', 'banner', `Relevé impossible : ${group.error}`));
    }
    if (group.explanation) {
      card.append(el('p', 'muted', group.explanation));
    }

    card.append(lagRow('Retard (messages)', measured(group.recordLag, counted)));
    card.append(lagRow('Retard (temps)', measured(group.lagMillis, lagDuration)));
    card.append(lagRow('État', el('span', null, [group.state, group.type].filter(Boolean).join(' · ') || '—')));
    if (group.partitionsWithoutCommit) {
      card.append(lagRow('Partitions sans commit', el('span', 'mono warn', group.partitionsWithoutCommit)));
    }
    if (data.topic && group.groupId) card.append(catchUpPanel(data.topic, group.groupId));
    wrap.append(card);
  }
  return wrap;
}

function lagRow(label, value) {
  const row = el('div', 'definition-row');
  row.append(el('span', 'label', label));
  row.append(value);
  return row;
}
