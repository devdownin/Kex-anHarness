// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Mémoire opérationnelle : ce que l'agent sait, séparé selon qu'un humain l'a validé ou non.
// La frontière n'est pas décidée ici — une compétence n'agit qu'approuvée, un incident n'est retenu
// qu'après confirmation, un souvenir n'est relu par personne — elle est seulement rendue visible,
// chaque élément avec sa provenance et son historique. Et chaque élément reste documentaire : il
// oriente une enquête, il ne prouve rien.

import { $, api, busy, el, empty, render, report, stamp, stateTag } from './core.js';

const BASE = '/api/agent/operational-memory';
const SIMILAR = '/api/agent/investigations/memory/incidents/similar';

const VALIDATION = {
  VALIDATED: { state: 'OK', label: 'Validé par un opérateur', group: 'validated' },
  PENDING: { state: 'PENDING', label: 'Proposé, en attente de revue', group: 'proposed' },
  AGENT_WRITTEN: { state: 'UNKNOWN', label: 'Écrit par l’agent, jamais revu', group: 'proposed' },
  REJECTED: { state: 'ERROR', label: 'Rejeté', group: 'dismissed' },
  RETIRED: { state: 'WARNING', label: 'Retiré', group: 'dismissed' },
};

const COMPARTMENTS = { runbooks: 'Runbook', incidents: 'Incident', facts: 'Souvenir' };

const SOURCES = { audit: 'audit', enregistrement: 'fiche' };

export async function view() {
  await render($('#operational-memory'), () => api(BASE), draw);
}

export function draw(data) {
  const wrap = el('div', 'stack');
  const items = [];
  const unavailable = [];
  data.compartments.forEach((compartment) => {
    if (!compartment.available) unavailable.push(compartment);
    else items.push(...compartment.items);
  });

  wrap.append(summary(items));
  unavailable.forEach((compartment) => {
    const note = el('p', 'state source-unavailable');
    note.dataset.compartment = compartment.name;
    note.append(el('strong', null, `${COMPARTMENTS[compartment.name] ?? compartment.name}s : source indisponible. `),
      document.createTextNode(compartment.reason ?? 'Raison non rendue.'));
    wrap.append(note);
  });

  const columns = el('div', 'memory-columns');
  columns.append(
    column('validated', 'Validé par un opérateur',
      'Approuvé ou confirmé par un humain nommé. Utilisable comme référence, toujours documentaire.',
      items.filter((item) => VALIDATION[item.validation]?.group === 'validated'),
      'Rien n’a encore été validé.'),
    column('proposed', 'Proposé, non validé',
      'Ce que l’agent a écrit, ou ce qui attend encore une revue humaine. À lire comme une hypothèse.',
      items.filter((item) => VALIDATION[item.validation]?.group === 'proposed'),
      'Aucune proposition en attente.'));
  wrap.append(columns);

  const dismissed = items.filter((item) => VALIDATION[item.validation]?.group === 'dismissed');
  if (dismissed.length) {
    const details = el('details', 'memory-dismissed');
    details.append(el('summary', null, `Écarté par un opérateur (${dismissed.length})`));
    const list = el('ul', 'memory-list');
    dismissed.forEach((item) => list.append(card(item)));
    details.append(list);
    wrap.append(details);
  }

  wrap.append(el('p', 'hint',
    `Historique lu dans la fiche de chaque élément et dans les ${data.audit_window} dernières entrées d’audit : `
    + 'une étape plus ancienne que cette fenêtre n’y figure pas.'));
  return wrap;
}

function summary(items) {
  const counts = new Map();
  items.forEach((item) => counts.set(item.validation, (counts.get(item.validation) ?? 0) + 1));
  const row = el('div', 'memory-summary');
  row.setAttribute('role', 'list');
  Object.entries(VALIDATION).forEach(([key, meta]) => {
    const cell = el('span', 'memory-count');
    cell.setAttribute('role', 'listitem');
    cell.dataset.validation = key;
    cell.append(stateTag(meta.state, meta.label), el('strong', null, String(counts.get(key) ?? 0)));
    row.append(cell);
  });
  return row;
}

function column(group, title, hint, items, emptyText) {
  const section = el('section', 'memory-column');
  section.dataset.group = group;
  section.append(el('h3', null, `${title} (${items.length})`), el('p', 'hint', hint));
  if (!items.length) {
    section.append(empty(emptyText));
    return section;
  }
  const list = el('ul', 'memory-list');
  items.forEach((item) => list.append(card(item)));
  section.append(list);
  return section;
}

export function card(item) {
  const meta = VALIDATION[item.validation] ?? { state: 'UNKNOWN', label: item.validation };
  const node = el('li', 'memory-item');
  node.dataset.validation = item.validation;
  node.dataset.compartment = item.compartment;
  const head = el('header');
  head.append(el('span', 'chip', COMPARTMENTS[item.compartment] ?? item.compartment),
    el('span', 'strong', item.title ?? item.id), stateTag(meta.state, meta.label));
  node.append(head);
  if (item.summary && item.summary !== item.title) node.append(el('p', null, item.summary));
  node.append(el('p', 'hint provenance', provenance(item)));
  const refs = Object.entries(item.refs ?? {});
  if (refs.length) {
    const chips = el('div', 'chips');
    refs.forEach(([key, value]) => chips.append(el('code', 'chip', `${key} : ${value}`)));
    node.append(chips);
  }
  node.append(history(item.history ?? []));
  return node;
}

/** Qui a proposé, qui a validé : un nom absent se dit absent, il ne se devine pas. */
export function provenance(item) {
  const parts = [];
  if (item.proposed_by || item.proposed_at) {
    parts.push(`Proposé par ${item.proposed_by ?? 'auteur non enregistré'}${item.proposed_at ? ` le ${stamp(item.proposed_at)}` : ''}`);
  }
  if (item.validation === 'VALIDATED' || item.validated_by) {
    parts.push(item.validated_by
      ? `validé par ${item.validated_by}${item.validated_at ? ` le ${stamp(item.validated_at)}` : ''}`
      : `validé${item.validated_at ? ` le ${stamp(item.validated_at)}` : ''}, validateur non enregistré`);
  }
  else if (item.validation === 'PENDING') parts.push('aucune revue à ce jour');
  else if (item.validation === 'AGENT_WRITTEN') parts.push('aucune revue prévue');
  parts.push('documentaire : oriente, ne prouve pas');
  return parts.join(' · ');
}

function history(steps) {
  const details = el('details', 'memory-history');
  details.append(el('summary', null, `Historique de validation (${steps.length})`));
  if (!steps.length) {
    details.append(el('p', 'hint', 'Aucune étape enregistrée.'));
    return details;
  }
  const list = el('ol', 'memory-steps');
  steps.forEach((step) => {
    const line = el('li');
    line.append(el('span', 'time', stamp(step.at)), el('span', 'strong', ` ${step.action}`),
      el('span', null, ` — ${step.actor ?? 'acteur non enregistré'}`));
    if (step.reason) line.append(el('span', 'muted', ` : ${step.reason}`));
    line.append(el('span', 'chip source', SOURCES[step.source] ?? step.source));
    list.append(line);
  });
  details.append(list);
  return details;
}

/* ── Incidents similaires ─────────────────────────────────────────────── */

/** Construit une fois : un sondage de fond ne doit pas effacer une recherche en cours de lecture. */
export function similarPanel() {
  const host = $('#similar-incidents');
  if (!host || host.firstChild) return;
  const form = el('form', 'row-end similar-form');
  const alert = field('Alerte', 'alert_name', 'ex. ConsumerLagHigh');
  const labels = field('Labels', 'labels', 'topic=orders, group=billing');
  const text = field('Symptômes', 'query', 'ex. lag croissant après redémarrage');
  const submit = el('button', 'primary', 'Chercher');
  submit.type = 'submit';
  form.append(alert.wrap, labels.wrap, text.wrap, submit);
  const results = el('div', 'similar-results');
  results.setAttribute('aria-live', 'polite');
  results.append(empty('Décrivez une alerte pour retrouver les incidents clos qui lui ressemblent.',
    'La même recherche que celle d’une investigation : même alerte, labels communs, mots communs.'));
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const query = similarQuery(alert.input.value, labels.input.value, text.input.value);
    if (!query) {
      results.replaceChildren(empty('Renseignez une alerte, un label ou des symptômes.'));
      return;
    }
    busy(submit, () => search(query, results));
  });
  host.replaceChildren(form, results);
}

function field(label, name, placeholder) {
  const wrap = el('label', 'field');
  const input = el('input');
  input.name = name;
  input.placeholder = placeholder;
  wrap.append(el('span', null, label), input);
  return { wrap, input };
}

/** Chaîne de requête, ou {@code null} quand rien n'est renseigné ; un label mal formé est envoyé tel quel et refusé par le serveur. */
export function similarQuery(alertName, labels, text) {
  const params = new URLSearchParams();
  if (alertName.trim()) params.set('alert_name', alertName.trim());
  labels.split(',').map((label) => label.trim()).filter(Boolean).forEach((label) => params.append('label', label));
  if (text.trim()) params.set('query', text.trim());
  return [...params.keys()].length ? params.toString() : null;
}

async function search(query, host) {
  host.replaceChildren(el('p', 'state loading', 'Recherche…'));
  try {
    host.replaceChildren(drawMatches(await api(`${SIMILAR}?${query}`)));
  }
  catch (error) {
    if (error.status === 404) {
      host.replaceChildren(empty('Mémoire d’incidents indisponible.',
        'Les investigations sont éteintes (kex.agent.investigation.enabled) : aucun incident n’est retenu.'));
      return;
    }
    host.replaceChildren(empty('La recherche a échoué.', error.message));
    report(error);
  }
}

function reasonChannel(reason) {
  const low = String(reason || '').toLowerCase();
  if (low.includes('vectoriel')) return 'vector';
  if (low.includes('topologique') || low.includes('label')) return 'topology';
  if (low.includes('runbook')) return 'guardrail';
  if (low.includes('convergence')) return 'convergence';
  return 'lexical';
}

export function drawMatches(matches) {
  if (!matches.length) {
    return empty('Aucun incident clos proche.',
      'Seules les investigations closes après une confirmation humaine sont retenues, dans la durée de rétention.');
  }
  const list = el('ul', 'memory-list similar-list');
  matches.forEach(({ incident, similarity, reasons }) => {
    const node = el('li', 'memory-item');
    node.dataset.validation = 'VALIDATED';
    const head = el('header');
    head.append(el('span', 'mono strong', incident.incident_id), el('span', null, incident.alert_name ?? '—'),
      el('span', 'chip', `proximité ${similarity.toFixed(2)}`));
    node.append(head);
    if (incident.root_cause) node.append(el('p', null, `Cause retenue : ${incident.root_cause}`));
    if (reasons?.length) {
      const reasonLine = el('p', 'hint rrf-reasons');
      reasonLine.append(document.createTextNode('Rapproché par : '));
      reasons.forEach((reason, idx) => {
        if (idx > 0) reasonLine.append(document.createTextNode(' '));
        const chip = el('span', `chip rrf-chip rrf-${reasonChannel(reason)}`, reason);
        chip.dataset.channel = reasonChannel(reason);
        reasonLine.append(chip);
      });
      node.append(reasonLine);
    }
    const lines = [`Clos le ${stamp(incident.closed_at)}`,
      incident.validated_by ? `confirmé par ${incident.validated_by}` : 'validateur non enregistré'];
    if (incident.runbook_id) lines.push(`runbook ${incident.runbook_id}`);
    lines.push('documentaire : oriente, ne prouve pas');
    node.append(el('p', 'hint provenance', lines.join(' · ')));
    list.append(node);
  });
  return list;
}
