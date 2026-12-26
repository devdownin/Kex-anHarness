// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Propositions de configuration de la supervision ARGOS (A2.8) : les trancher, les appliquer à
// Explorer, et voir où en est la synchronisation. Le panneau n'existe que si le serveur monte les
// propositions : une fonction éteinte ne s'affiche pas comme une panne.

import { $, api, busy, confirmAction, el, featureEnabled, onCredentialChange, report, stamp, stateTag } from './core.js';
import {
  DRIFT_LABELS, PROPOSAL_LABELS, REQUIREMENT_LABELS, applyLabel, byUrgency, driftTag, lastReason, matchesFilter,
  proposalActions, proposalTag, requirementLine, requirementTag,
} from './proposal-model.js';

const BASE = '/api/agent/supervision';
let generation = 0;
let selected = null;
let filter = 'ACTION';
let sync = false;
let measured = false;
let inFlight = false;

function clear() {
  generation += 1; selected = null;
  $('#proposals-list').replaceChildren(); $('#proposal-detail').replaceChildren(); $('#proposals-drift').replaceChildren();
  $('#requirements-list').replaceChildren();
}
onCredentialChange(clear);

export async function view() {
  if (inFlight) return;
  inFlight = true;
  const current = generation;
  const panel = $('#proposals-panel');
  try {
    const [enabled, syncEnabled, requirementsEnabled] = await Promise.all([featureEnabled('proposals'),
      featureEnabled('metricSync'), featureEnabled('requirements')]);
    if (current !== generation) return;
    panel.hidden = !enabled;
    if (!enabled) return;
    sync = syncEnabled; measured = requirementsEnabled;
    $('#proposals-requirements').hidden = !measured;
    const proposals = await api(`${BASE}/proposals`);
    if (current !== generation) return;
    const shown = proposals.filter((proposal) => matchesFilter(proposal, filter));
    $('#proposals-note').textContent = proposals.length
      ? `${shown.length} proposition(s) dans cette vue sur ${proposals.length}.`
      : 'Aucune proposition : aucun manifeste de supervision reçu pour l’instant.';
    $('#proposals-list').replaceChildren(...shown.map(row));
    const active = proposals.find((proposal) => proposal.id === selected);
    if (active) render(active); else $('#proposal-detail').replaceChildren();
    // L'un en panne n'efface pas l'autre : ce sont deux sources distinctes.
    const outcomes = await Promise.allSettled([drift(current), requirements(current)]);
    const failed = outcomes.find((outcome) => outcome.status === 'rejected');
    if (failed) throw failed.reason;
  } catch (error) {
    if (current === generation) $('#proposals-note').textContent = error.message;
  } finally { inFlight = false; }
}

function row(proposal) {
  const card = el('article', 'card decision-card');
  card.dataset.state = proposalTag(proposal.state);
  const head = el('header');
  const open = el('button', 'ghost', `${proposal.componentId} @ ${proposal.commit}`);
  open.type = 'button'; open.dataset.proposalId = proposal.id;
  open.addEventListener('click', () => { selected = proposal.id; render(proposal); });
  head.append(el('span', 'time', stamp(proposal.proposedAt)), open,
    stateTag(proposalTag(proposal.state), PROPOSAL_LABELS[proposal.state] || proposal.state));
  card.append(head);
  const reason = lastReason(proposal);
  if (reason) card.append(el('p', 'hint', reason));
  return card;
}

function render(proposal) {
  const content = proposal.content || {};
  const host = $('#proposal-detail');
  const title = el('h3', null, `${proposal.componentId} @ ${proposal.commit}`);
  const facts = el('p', 'hint', [PROPOSAL_LABELS[proposal.state] || proposal.state,
    `propriétaire ${proposal.owner || 'non déclaré'}`, proposal.approvedBy ? `approuvée par ${proposal.approvedBy}` : null]
    .filter(Boolean).join(' · '));
  const metrics = el('ul');
  (content.metrics || []).forEach((metric) => metrics.append(el('li', null,
    `${metric.nfrId} · ${metric.metric} ${metric.comparator || ''} ${metric.threshold ?? ''} ${metric.unit || ''}`
      + ` · ${metric.dataSource}${metric.appliesTo?.length ? ` · ${metric.appliesTo.join(', ')}` : ''}`)));
  const processes = el('ul');
  (content.processes || []).forEach((process) => processes.append(el('li', null,
    `${process.processId} · ${(process.topics || []).join(', ') || 'aucun topic'}`)));
  const blocks = [title, facts,
    el('h4', null, 'ENF mesurables'), (content.metrics || []).length ? metrics : el('p', 'hint', 'Aucune.'),
    el('h4', null, 'Processus'), (content.processes || []).length ? processes : el('p', 'hint', 'Aucun.')];
  if ((content.unsupervised || []).length) {
    blocks.push(el('p', 'hint', `Non supervisées (aucune source déclarée) : ${content.unsupervised.join(', ')}`));
  }
  if ((content.incompatibilities || []).length) {
    const list = el('ul');
    content.incompatibilities.forEach((item) => list.append(el('li', null,
      `${item.type} · ${item.subject} · ${(item.components || []).join(', ')}`)));
    blocks.push(el('h4', null, 'Écarts d’architecture qui touchent ce composant'), list);
  }
  const history = el('ol');
  (proposal.history || []).forEach((step) => history.append(el('li', null,
    `${stamp(step.at)} · ${PROPOSAL_LABELS[step.to] || step.to} · ${step.actor}${step.reason ? ` · ${step.reason}` : ''}`)));
  const historyBlock = el('details');
  historyBlock.append(el('summary', null, `Historique (${(proposal.history || []).length})`), history);
  const actions = el('div', 'panel-actions');
  const outcome = el('div');
  outcome.id = 'proposal-outcome';
  for (const action of proposalActions(proposal, sync)) {
    if (action === 'approve') actions.append(button('Approuver', async () => {
      const answer = await confirmAction({ title: 'Approuver cette configuration', accept: 'Approuver',
        reasonLabel: 'Motif (facultatif)', lines: [['Composant', `${proposal.componentId} @ ${proposal.commit}`],
          ['ENF mesurables', String((content.metrics || []).length)],
          ['Conséquence', 'La configuration pourra être appliquée à Explorer, par quelqu’un d’autre que vous.']] });
      if (answer.confirmed) await decide(proposal, 'approve', answer.reason);
    }, 'primary'));
    if (action === 'reject') actions.append(button('Refuser', async () => {
      const answer = await confirmAction({ title: 'Refuser cette configuration', accept: 'Refuser',
        reasonLabel: 'Motif (renvoyé au propriétaire du composant)', reasonRequired: true,
        lines: [['Composant', `${proposal.componentId} @ ${proposal.commit}`]] });
      if (answer.confirmed && answer.reason) await decide(proposal, 'reject', answer.reason);
    }, 'ghost danger'));
    if (action === 'apply') actions.append(button(applyLabel(proposal.state), async () => {
      const accepted = await confirmAction({ title: 'Appliquer à Explorer', accept: applyLabel(proposal.state),
        lines: [['Composant', `${proposal.componentId} @ ${proposal.commit}`],
          ['Conséquence', 'Les métriques déclarées sont créées ou mises à jour dans Explorer ; celles que le manifeste ne déclare plus sont dépréciées. Un nouvel essai ne crée rien en double.']] });
      if (accepted) await apply(proposal);
    }, 'primary'));
    if (action === 'plan') actions.append(button('Voir ce qui serait envoyé', () => plan(proposal, outcome), 'ghost'));
  }
  host.replaceChildren(...blocks, historyBlock, actions, outcome);
}

function button(label, run, className) {
  const node = el('button', className, label); node.type = 'button';
  node.addEventListener('click', () => busy(node, run)); return node;
}

async function decide(proposal, verb, reason) {
  const current = generation;
  try {
    const next = await api(`${BASE}/proposals/${encodeURIComponent(proposal.id)}/${verb}`,
      { method: 'POST', body: reason ? { reason } : {} });
    if (current !== generation) return;
    selected = next.id; render(next); await view();
  } catch (error) { if (current === generation) report(error); }
}

async function apply(proposal) {
  const current = generation;
  try {
    const result = await api(`${BASE}/proposals/${encodeURIComponent(proposal.id)}/apply`, { method: 'POST' });
    if (current !== generation) return;
    selected = result.proposal.id;
    render(result.proposal);
    await view();
    if (current !== generation) return;
    // Après le rafraîchissement, qui redessine le détail : ce que l'essai a donné reste lisible.
    const lines = [...(result.findings || []).map((finding) => `Vérification : ${finding}`),
      ...(result.skipped || []).map((skip) => `Écartée ${skip.nfrId} : ${skip.reason}`)];
    $('#proposal-outcome')?.replaceChildren(
      el('p', 'hint', `Résultat : ${PROPOSAL_LABELS[result.proposal.state] || result.proposal.state}`),
      ...lines.map((line) => el('p', 'hint', line)));
  } catch (error) { if (current === generation) report(error); }
}

async function plan(proposal, outcome) {
  const current = generation;
  try {
    const result = await api(`${BASE}/proposals/${encodeURIComponent(proposal.id)}/plan`);
    if (current !== generation) return;
    const commands = el('ul');
    result.commands.forEach((command) => commands.append(el('li', null,
      `${command.externalKey} · ${command.state} · ${command.metric?.templateType || '—'}`)));
    const skipped = el('ul');
    result.skipped.forEach((skip) => skipped.append(el('li', null, `${skip.nfrId} : ${skip.reason}`)));
    outcome.replaceChildren(el('h4', null, `Envoyé à Explorer (${result.environment})`),
      result.commands.length ? commands : el('p', 'hint', 'Rien.'),
      el('h4', null, 'Écarté'), result.skipped.length ? skipped : el('p', 'hint', 'Rien.'));
  } catch (error) { if (current === generation) report(error); }
}

async function drift(current) {
  const host = $('#proposals-drift');
  if (!sync) {
    host.replaceChildren(el('p', 'hint', 'Réconciliation vers Explorer éteinte sur ce serveur '
      + '(kex.agent.argos.sync.enabled) : les propositions se tranchent ici, sans être appliquées.'));
    return;
  }
  const reports = await api(`${BASE}/sync/drift`);
  if (current !== generation) return;
  if (!reports.length) {
    host.replaceChildren(el('p', 'hint', 'Aucun composant vérifié pour l’instant : rien à comparer.'));
    return;
  }
  const list = el('div', 'cards wide');
  reports.forEach((report) => {
    const card = el('article', 'card');
    card.dataset.state = driftTag(report.status);
    const head = el('header');
    head.append(el('span', 'time', stamp(report.checkedAt)), el('h4', null, `${report.componentId} @ ${report.commit}`),
      stateTag(driftTag(report.status), DRIFT_LABELS[report.status] || report.status));
    card.append(head);
    (report.findings || []).forEach((finding) => card.append(el('p', 'hint', finding)));
    list.append(card);
  });
  host.replaceChildren(list);
}

async function requirements(current) {
  if (!measured) return;
  const host = $('#requirements-list');
  const readings = await api(`${BASE}/requirements`);
  if (current !== generation) return;
  if (!readings.length) {
    host.replaceChildren(el('p', 'hint', 'Aucun verdict : aucun contrat approuvé ne déclare d’exigence « data_source: prometheus » '
      + 'pour cet environnement, ou le premier contrôle n’a pas encore eu lieu.'));
    return;
  }
  const list = el('div', 'cards wide');
  byUrgency(readings).forEach((reading) => {
    const card = el('article', 'card');
    card.dataset.state = requirementTag(reading.status);
    const head = el('header');
    head.append(el('span', 'time', stamp(reading.checkedAt)), el('h4', null, `${reading.componentId} · ${reading.nfrId}`),
      stateTag(requirementTag(reading.status), REQUIREMENT_LABELS[reading.status] || reading.status));
    card.append(head, el('p', null, `${reading.metric} (${reading.aggregation}, ${reading.window}) : ${requirementLine(reading)}`));
    if (reading.reason) card.append(el('p', 'hint', reading.reason));
    if (reading.status === 'BREACHED') card.append(el('p', 'hint', `Depuis ${stamp(reading.since)}, aux contrôles de Kex.`));
    if (reading.investigation) {
      const follow = el('p', 'hint', 'Suivie par ');
      const link = el('a', null, reading.investigation);
      link.href = '#/investigations';
      follow.append(link);
      card.append(follow);
    }
    if (reading.query) {
      const proof = el('details');
      proof.append(el('summary', null, 'Requête Prometheus'), el('pre', 'dump', reading.query));
      card.append(proof);
    }
    list.append(card);
  });
  host.replaceChildren(list);
}

export function wire() {
  $('#refresh-proposals').addEventListener('click', view);
  document.querySelectorAll('[data-proposal-filter]').forEach((chip) => chip.addEventListener('click', () => {
    filter = chip.dataset.proposalFilter;
    document.querySelectorAll('[data-proposal-filter]').forEach((other) =>
      other.setAttribute('aria-pressed', String(other === chip)));
    view();
  }));
}
