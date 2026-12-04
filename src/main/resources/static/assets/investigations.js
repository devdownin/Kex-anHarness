// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Investigations (Évolution 3, Phase 1) : la fiche que le moteur tient pour chaque alerte —
// hypothèses concurrentes, preuves enregistrées par le harnais, transitions horodatées. Le score
// affiché est celui que le harnais a calculé, jamais celui que le modèle aurait écrit. La route
// n'existe que si `kex.agent.investigation.enabled` vaut `true` : un 404 dit « éteinte ».

import {
  $, ago, api, busy, confirmAction, el, empty, errorState, featureApi, inOperatorPeriod, render, sortable, stamp,
  markInactive, stateTag, toast, unavailableFeature,
} from './core.js';
import { investigationCounts } from './investigation-summary.js';

const BASE = '/api/agent/investigations';

// Un état d'investigation se lit d'un coup d'œil : glyphe et libellé, jamais la couleur seule.
const STATES = {
  INGESTED: ['PENDING', 'Reçue'],
  TRIAGED: ['PENDING', 'Triée'],
  HYPOTHESIZING: ['RUNNING', 'Hypothèses'],
  INVESTIGATING: ['RUNNING', 'Collecte'],
  EVALUATING: ['RUNNING', 'Évaluation'],
  DIAGNOSED: ['OK', 'Diagnostiquée'],
  AWAITING_APPROVAL: ['WARNING', 'Attend une approbation'],
  REMEDIATING: ['RUNNING', 'Remédiation'],
  VERIFYING: ['RUNNING', 'Vérification'],
  VERIFICATION_FAILED: ['ERROR', 'Vérification en échec'],
  CONFIRMING: ['WARNING', 'À confirmer'],
  CLOSED: ['OK', 'Close'],
  ESCALATED: ['ERROR', 'Escaladée'],
  CANCELLED: ['UNKNOWN', 'Annulée'],
};
const HYPOTHESIS_STATES = {
  PROPOSED: ['PENDING', 'Proposée'],
  SUPPORTED: ['RUNNING', 'Étayée'],
  CONFIRMED: ['OK', 'Confirmée'],
  REFUTED: ['ERROR', 'Réfutée'],
  INCONCLUSIVE: ['UNKNOWN', 'Non concluante'],
};
const ESCALATABLE = new Set(['INVESTIGATING', 'EVALUATING', 'AWAITING_APPROVAL', 'CONFIRMING', 'VERIFICATION_FAILED']);

const tag = (table, state) => stateTag(...(table[state] || ['UNKNOWN', state]));

let selected = null;

const INVESTIGATIONS_PROPERTY = 'kex.agent.investigation.enabled vaut false : aucune alerte n’ouvre d’investigation.';
const investigationsOff = () => unavailableFeature('Investigations automatiques désactivées.',
  'Les alertes restent suivies dans Incidents & anomalies ; aucune enquête automatique ne les approfondit.',
  INVESTIGATIONS_PROPERTY);

export async function view() {
  await list();
  if (selected) await detail(selected);
}

async function load() {
  try {
    return { rows: await featureApi('investigations', BASE) };
  }
  catch (error) {
    if (error.status === 404) return { disabled: true };
    throw error;
  }
}

async function list() {
  await render($('#investigation-list'), load, (data) => {
    if (data.disabled) {
      $('#investigation-detail').hidden = true;
      return investigationsOff();
    }
    if (!data.rows.length) {
      return empty('Aucune investigation ouverte.',
        'Une alerte ouvre une investigation ; une seconde alerte identique la rejoint au lieu d’en ouvrir une autre.');
    }
    const table = el('table', 'grid');
    const head = el('tr');
    ['Investigation', 'Alerte', 'État', 'Appels d’outils', 'Jetons', 'Mise à jour'].forEach((label) => head.append(el('th', null, label)));
    const thead = el('thead');
    thead.append(head);
    const body = el('tbody');
    data.rows.forEach((row) => body.append(line(row)));
    table.append(thead, body);
    const scroll = el('div', 'scroll-x');
    scroll.append(sortable(table));
    return scroll;
  });
}

function line(row) {
  const tr = el('tr');
  const open = el('button', 'ghost mono', row.id);
  open.type = 'button';
  open.setAttribute('aria-label', `Ouvrir la fiche ${row.id}`);
  open.addEventListener('click', () => detail(row.id));
  const id = el('td');
  id.append(open);
  tr.append(id, el('td', 'strong', row.alert_name ?? '—'));
  const state = el('td');
  state.append(tag(STATES, row.state));
  tr.append(state);
  const calls = el('td', null, row.budget?.max_tool_calls ? `${row.tool_calls} / ${row.budget.max_tool_calls}` : row.tool_calls);
  calls.dataset.sort = row.tool_calls;
  const tokens = el('td', null, row.budget?.max_tokens ? `${row.tokens} / ${row.budget.max_tokens}` : row.tokens);
  tokens.dataset.sort = row.tokens;
  const updated = el('td', null, ago(row.updated_at) ?? '—');
  if (row.updated_at) updated.dataset.sort = row.updated_at;
  tr.append(calls, tokens, updated);
  return tr;
}

async function detail(id) {
  selected = id;
  const host = $('#investigation-detail');
  host.hidden = false;
  await render(host, async () => {
    const path = `${BASE}/${encodeURIComponent(id)}`;
    // Le registre est une lecture à part : son échec se dit dans la fiche sans la remplacer.
    const [investigation, ledger] = await Promise.all([api(path),
      api(`${path}/ledger`).then((value) => (typeof value?.confidence_threshold === 'number' && Array.isArray(value.hypotheses)
        ? { value } : { error: new Error('réponse inattendue') }), (error) => ({ error }))]);
    return { investigation, ledger };
  }, ({ investigation, ledger }) => sheet(investigation, ledger));
}

function sheet(investigation, ledgerResult = { value: null }) {
  const ledger = ledgerResult.value;
  const root = el('div');
  const head = el('div', 'panel-head');
  const title = el('div');
  title.append(el('span', 'panel-kicker', investigation.alert?.alert_name ?? 'Investigation'), el('h2', 'mono', investigation.id));
  head.append(title, actions(investigation));
  root.append(head);

  const facts = el('p', 'hint');
  facts.append(tag(STATES, investigation.state),
    el('span', null, ` · ${investigation.tool_calls} appel(s) d’outil · ${investigation.tokens} jeton(s) · ouverte ${ago(investigation.created_at) ?? ''}`));
  if (investigation.diagnosis) facts.append(el('span', 'strong', ` · diagnostic : ${investigation.diagnosis}`));
  if (ledger) facts.append(el('span', null, ` · seuil de confiance ${ledger.confidence_threshold.toFixed(2)}`));
  root.append(facts);
  if (ledgerResult.error) {
    root.append(el('p', 'banner', `Registre des preuves illisible (${ledgerResult.error.message || 'erreur'}) : `
      + 'le sort de chaque preuve citée n’est pas affiché, les scores restent ceux du harnais.'));
  }

  const entries = new Map((ledger?.hypotheses || []).map((entry) => [entry.hypothesis_id, entry]));
  root.append(el('h3', null, 'Hypothèses'));
  if (!investigation.hypotheses.length) root.append(empty('Aucune hypothèse posée.'));
  investigation.hypotheses.forEach((hypothesis) =>
    root.append(hypothesisCard(hypothesis, entries.get(hypothesis.hypothesis_id), ledger?.confidence_threshold)));

  root.append(el('h3', null, 'Appels d’outils enregistrés par le harnais'));
  root.append(investigation.observations.length ? observations(investigation.observations, ledger)
    : empty('Aucun appel d’outil enregistré.'));

  if (ledger) root.append(linkedMemory(ledger.memory || []));

  // Alertes voisines rattachées plutôt qu'ouvertes à part (ADR-08) : chacune dit pourquoi.
  const signals = investigation.signals ?? [];
  if (signals.length) {
    root.append(el('h3', null, `Signaux rattachés (${signals.length})`));
    const list = el('ul');
    signals.forEach((signal) => {
      const item = el('li');
      item.append(el('span', 'strong', signal.alert_name ?? '—'), el('span', 'muted', ` ${stamp(signal.received_at)} `),
        el('span', null, `${signal.source ?? ''} — ${signal.reason ?? ''}`));
      list.append(item);
    });
    root.append(list);
  }

  root.append(el('h3', null, 'Transitions'));
  const events = el('ol');
  investigation.events.forEach((event) => {
    const item = el('li');
    item.append(tag(STATES, event.to), el('span', 'muted', ` ${stamp(event.at)} `), el('span', null, event.reason ?? ''));
    events.append(item);
  });
  root.append(events);
  return root;
}

function hypothesisCard(hypothesis, entry, threshold) {
  const card = el('article', 'card');
  card.dataset.state = (HYPOTHESIS_STATES[hypothesis.status] || ['UNKNOWN'])[0];
  const head = el('p');
  head.append(el('span', 'mono strong', hypothesis.hypothesis_id), el('span', null, ' '), tag(HYPOTHESIS_STATES, hypothesis.status));
  const score = hypothesis.confidence_score;
  // Le score est celui du harnais ; absent, il n'a pas encore été calculé, ce qui n'est pas zéro.
  head.append(el('span', 'muted', score == null ? ' · score non calculé' : ` · score calculé ${score.toFixed(2)}`));
  if (threshold != null) head.append(el('span', 'muted', ` · seuil ${threshold.toFixed(2)}`));
  card.append(head, el('p', null, hypothesis.statement));
  if (entry?.blockers?.length) {
    const blockers = el('div', 'hypothesis-blockers');
    blockers.append(el('p', 'hint', 'Ce qui la retient sous le seuil :'));
    const list = el('ul', 'compact-list');
    entry.blockers.forEach((blocker) => list.append(el('li', null, blocker)));
    blockers.append(list);
    card.append(blockers);
  }
  if (entry) card.append(evidenceVerdicts(entry.evidence || []));
  else {
    const cite = (label, list) => {
      if (!list?.length) return;
      card.append(el('p', 'hint', `${label} : ${list.map((e) => `${e.evidence_id ?? '?'} (${e.tool})`).join(', ')}`));
    };
    cite('À l’appui', hypothesis.supporting_evidence);
    cite('Contre', hypothesis.refuting_evidence);
  }
  if (hypothesis.missing_checks?.length) card.append(el('p', 'hint', `Contrôles manquants : ${hypothesis.missing_checks.join(' ; ')}`));
  return card;
}

/** Chaque preuve citée, comptée ou écartée avec son motif : c'est le harnais qui en décide. */
function evidenceVerdicts(verdicts) {
  if (!verdicts.length) return el('p', 'hint', 'Aucune preuve citée.');
  const list = el('ul', 'evidence-verdicts');
  verdicts.forEach((verdict) => {
    const item = el('li');
    item.dataset.counted = String(verdict.counted);
    item.append(el('span', 'evidence-role', verdict.role === 'refuting' ? 'contre' : 'à l’appui'),
      el('span', 'mono', `${verdict.evidence_id ?? '?'} (${verdict.tool})`),
      el('span', 'evidence-verdict', verdict.counted ? 'comptée' : `écartée : ${verdict.ignored_reason}`));
    list.append(item);
  });
  return list;
}

function observations(rows, ledger) {
  // Qui cite chaque appel, et s'il y a compté : lu sur le registre, jamais déduit ici.
  const citations = new Map();
  (ledger?.hypotheses || []).forEach((entry) => (entry.evidence || []).forEach((verdict) => {
    const list = citations.get(verdict.evidence_id) || [];
    list.push(`${entry.hypothesis_id}${verdict.counted ? '' : ' (écartée)'}`);
    citations.set(verdict.evidence_id, list);
  }));
  const table = el('table', 'grid');
  const head = el('tr');
  const columns = ['Preuve', 'Outil', 'Source', 'Statut', 'Mesurée', 'Couverture', 'Exécutée'];
  if (ledger) columns.push('Citée par');
  columns.forEach((label) => head.append(el('th', null, label)));
  const thead = el('thead');
  thead.append(head);
  const body = el('tbody');
  rows.forEach((row) => {
    const tr = el('tr');
    const kind = row.documentary ? 'document (oriente, ne prouve pas)' : row.status;
    tr.append(el('td', 'mono', row.evidence_id), el('td', 'mono', row.tool), el('td', null, row.source),
      el('td', null, kind), el('td', null, row.measured ? 'oui' : 'non'),
      el('td', null, row.stop_reason ?? 'non rendue'), el('td', null, stamp(row.executed_at)));
    if (ledger) {
      const cited = citations.get(row.evidence_id);
      tr.append(el('td', cited ? 'mono' : 'muted', cited ? cited.join(', ') : 'aucune hypothèse'));
    }
    body.append(tr);
  });
  table.append(thead, body);
  const scroll = el('div', 'scroll-x');
  scroll.append(table);
  return scroll;
}

/** Incidents passés proches : ils orientent, ils ne prouvent rien et ne pèsent pas dans le score. */
function linkedMemory(incidents) {
  const section = el('section', 'linked-memory');
  section.append(el('h3', null, `Mémoire liée (${incidents.length})`));
  section.append(el('p', 'hint', 'Incidents clos qui ressemblent à celui-ci, rapprochés par une heuristique lisible : '
    + 'ils orientent les hypothèses, ils ne prouvent rien et ne comptent pas dans le score.'));
  if (!incidents.length) {
    section.append(empty('Aucun incident passé proche.', 'La mémoire épisodique ne retient que les investigations closes et confirmées.'));
    return section;
  }
  const list = el('ul', 'linked-incidents');
  incidents.forEach((incident) => {
    const item = el('li');
    item.append(el('span', 'mono strong', incident.incident_id),
      el('span', 'muted', ` ${incident.alert_name ?? '—'} · clos ${stamp(incident.closed_at)} · proximité ${incident.similarity.toFixed(2)}`));
    if (incident.root_cause) item.append(el('p', null, `Cause retenue : ${incident.root_cause}`));
    if (incident.reasons?.length) item.append(el('p', 'hint', incident.reasons.join(' · ')));
    list.append(item);
  });
  section.append(list);
  return section;
}

const RUNNABLE = new Set(['INGESTED', 'TRIAGED']);

function actions(investigation) {
  const bar = el('div', 'panel-actions');
  if (RUNNABLE.has(investigation.state)) bar.append(runAction(investigation));
  if (investigation.state === 'CONFIRMING') {
    bar.append(verdictAction(investigation, true), verdictAction(investigation, false));
  }
  if (investigation.state === 'INGESTED') bar.append(action(investigation, 'cancel', 'Annuler', 'Annulée avant le triage'));
  if (ESCALATABLE.has(investigation.state)) bar.append(action(investigation, 'escalate', 'Escalader', 'Passer la main à un humain'));
  return bar;
}

function action(investigation, verb, label, title) {
  const button = el('button', verb === 'escalate' ? 'ghost danger' : 'ghost', label);
  button.type = 'button';
  button.setAttribute('aria-label', `${label} : ${investigation.id}`);
  button.addEventListener('click', () => busy(button, async () => {
    const answer = await confirmAction({
      title, accept: label, reasonLabel: 'Motif', reasonRequired: true,
      lines: [['Investigation', investigation.id], ['Alerte', investigation.alert?.alert_name ?? '—']],
    });
    if (!answer.confirmed || !answer.reason) return;
    await api(`${BASE}/${encodeURIComponent(investigation.id)}/${verb}`, { method: 'POST', body: { reason: answer.reason } });
    toast(verb === 'escalate' ? 'Investigation escaladée.' : 'Investigation annulée.');
    await view();
  }));
  return button;
}

// La boucle tourne côté serveur, hors de la requête : 202 dit « accepté », la fiche se relit ensuite.
function runAction(investigation) {
  const button = el('button', 'primary', 'Lancer');
  button.type = 'button';
  button.setAttribute('aria-label', `Lancer : ${investigation.id}`);
  button.addEventListener('click', () => busy(button, async () => {
    // Sans motif demandé, confirmAction rend un booléen.
    const confirmed = await confirmAction({
      title: 'Lancer l’investigation', accept: 'Lancer',
      lines: [['Investigation', investigation.id], ['Alerte', investigation.alert?.alert_name ?? '—'],
        ['Outils', 'lecture seule, liste blanche du serveur']],
    });
    if (!confirmed) return;
    await api(`${BASE}/${encodeURIComponent(investigation.id)}/run`, { method: 'POST' });
    toast('Investigation lancée : la fiche se met à jour à chaque checkpoint.');
    await view();
  }));
  return button;
}

// Confirmée, l'investigation est close et entre en mémoire épisodique ; infirmée, elle est escaladée.
function verdictAction(investigation, confirmed) {
  const label = confirmed ? 'Confirmer' : 'Infirmer';
  const button = el('button', confirmed ? 'primary' : 'ghost danger', label);
  button.type = 'button';
  button.setAttribute('aria-label', `${label} : ${investigation.id}`);
  button.addEventListener('click', () => busy(button, async () => {
    const answer = await confirmAction({
      title: confirmed ? 'Confirmer le diagnostic' : 'Infirmer le diagnostic', accept: label,
      reasonLabel: confirmed ? 'Ce qui le confirme' : 'Ce qui le contredit', reasonRequired: true,
      lines: [['Investigation', investigation.id], ['Diagnostic', investigation.diagnosis ?? '—'],
        ['Suite', confirmed ? 'close, retenue en mémoire épisodique' : 'escaladée à un humain']],
    });
    if (!answer.confirmed || !answer.reason) return;
    await api(`${BASE}/${encodeURIComponent(investigation.id)}/confirm`,
      { method: 'POST', body: { confirmed, reason: answer.reason } });
    toast(confirmed ? 'Diagnostic confirmé : investigation close.' : 'Diagnostic infirmé : investigation escaladée.');
    await view();
  }));
  return button;
}

/**
 * Bloc « Investigations » du Centre d'opérations : décompte par état, lu sur la même liste que la
 * vue. Le témoin de chargement n'apparaît qu'au premier rendu — le sondage de fond ne doit pas
 * faire clignoter un bloc déjà affiché.
 */
export async function dashboard() {
  const host = $('#overview-investigations');
  if (!host) return;
  if (!host.firstChild) host.replaceChildren(el('p', 'state loading', 'Lecture des investigations…'));
  let data;
  try {
    data = await load();
  }
  catch (error) {
    host.replaceChildren(errorState(error, dashboard));
    return;
  }
  // Une fonction éteinte n'est pas une panne : son bloc se replie dans la ligne « Non activé ici »,
  // qui garde la propriété en détail technique.
  const panel = host.closest('[data-dashboard-block]');
  panel?.classList.toggle('dashboard-inactive', Boolean(data.disabled));
  if (data.disabled) {
    host.replaceChildren(investigationsOff());
    markInactive('investigations', 'Investigations automatiques', INVESTIGATIONS_PROPERTY);
    return;
  }
  markInactive('investigations', null, null);
  const counts = investigationCounts(data.rows, (iso) => inOperatorPeriod(iso));
  if (!counts.states.length) {
    host.replaceChildren(empty('Aucune investigation.',
      'Une alerte reçue ouvre une investigation ; les terminées comptent dans la période choisie.'));
    return;
  }
  const wrap = el('div', 'investigation-summary');
  const lead = el('p', 'investigation-summary-lead');
  lead.append(el('strong', 'tabular', counts.open), el('span', null, ` ouverte${counts.open === 1 ? '' : 's'}`));
  if (counts.awaitingHuman) {
    lead.append(el('span', null, ' · '), stateTag('PENDING', `${counts.awaitingHuman} attend${counts.awaitingHuman === 1 ? '' : 'ent'} un humain`));
  }
  if (counts.finished) lead.append(el('span', 'muted', ` · ${counts.finished} terminée${counts.finished === 1 ? '' : 's'} dans la période`));
  const list = el('ul', 'investigation-states');
  for (const [state, count] of counts.states) {
    const item = el('li');
    const link = el('a', 'investigation-state-link');
    link.href = '#/investigations';
    link.append(tag(STATES, state), el('span', 'tabular strong', count));
    link.setAttribute('aria-label', `${(STATES[state] || [null, state])[1]} : ${count}`);
    item.append(link);
    list.append(item);
  }
  wrap.append(lead, list);
  host.replaceChildren(wrap);
}

export function wire() {
  $('#refresh-investigations').addEventListener('click', view);
}
