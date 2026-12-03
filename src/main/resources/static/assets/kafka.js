// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Vue technique du cluster : topics, puis les groupes qui les lisent et leur retard. Second
// niveau délibérément — le tableau de bord métier n'a pas à en être saturé.

import { $, ago, api, el, empty, errorState, freshnessTag, openDrawer, registerDrawer, render, setDrawerParam, sortable, stateTag } from './core.js';
import * as sqlAssist from './kafka-sql-assist.js';
import { readingFacts, topicMissing } from './kafka-reading.js';
import * as topology from './topology.js';

export const sqlPanel = sqlAssist.panel;

const BASE = '/api/agent/kafka';
registerDrawer('topic', openTopic);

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
  if (!coverage || coverage.complete) return null;
  if (coverage.stopReason === 'NOT_REPORTED') {
    return el('p', 'hint', 'Cet outil ne rend pas d’enveloppe de couverture : on ne sait pas si le '
      + 'relevé est allé au bout.');
  }
  const missed = coverage.notReached?.length ? ` — non lu : ${coverage.notReached.join(', ')}` : '';
  return el('p', 'banner', `Relevé partiel (${coverage.stopReason})${missed}. Ce qui manque n’est `
    + 'pas « rien » : il n’a simplement pas été regardé.');
}

export async function topics() {
  await render($('#kafka-topics'), () => api(`${BASE}/topics`), (data) => {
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

/**
 * Le tiroir d'un topic se lit comme le flux : qui le produit, ce qu'il en est du topic, qui le lit
 * et avec quel retard, puis ce qui dépend de ces lecteurs. Quatre lectures indépendantes : l'échec
 * de l'une se dit à sa place sans emporter les autres.
 */
async function openTopic(topic, updateUrl = false) {
  // L'adresse porte le topic ouvert : un lien partagé rouvre la même chaîne.
  if (updateUrl) setDrawerParam('topic', topic);
  openDrawer(topic, el('p', 'state loading', 'Relevé du flux…'));
  const settle = (promise) => promise.then((value) => ({ value }), (error) => ({ error }));
  const [lag, activity, declared] = await Promise.all([
    settle(api(`${BASE}/topics/${encodeURIComponent(topic)}/lag`)),
    settle(api(`${BASE}/topics/${encodeURIComponent(topic)}/activity`)),
    settle(topology.load(`/topics/${encodeURIComponent(topic)}`)),
  ]);
  openDrawer(topic, flowPanel(topic, { lag, activity, declared }));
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

function flowPanel(topic, { lag, activity, declared }) {
  const wrap = el('div', 'flow-chain');
  const retry = () => openTopic(topic);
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
  groups.append(settled(lag, retry, (data) => lagPanel(data, topo && !topo.disabled ? topo.consumers : null)));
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

function lagPanel(data, declaredConsumers = null) {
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

  for (const group of data.groups) {
    const card = el('article', 'card');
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
