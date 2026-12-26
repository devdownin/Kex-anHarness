// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Registre d'agents A2A v1.0.1 (dans Intégrations) et suivi des délégations durables (dans Tâches).
// Aucune entrée de barre latérale supplémentaire : l'opérateur retrouve les pairs distants avec
// ses autres intégrations, et les délégations actives avec ses tâches.

import {
  $, api, busy, circuitLabel, circuitStateTag, confirmAction, el, empty, render, report, stamp, stateTag, toast,
} from './core.js';

const AGENTS_BASE = '/api/agent/a2a/agents';
const DELEGATIONS_BASE = '/api/agent/a2a/delegations';
const METRICS_BASE = '/api/agent/a2a/metrics';

const TRUST_LABELS = {
  INTERNAL: 'Interne',
  APPROVED_EXTERNAL: 'Externe approuvé',
  LIMITED_EXTERNAL: 'Externe limité',
  UNTRUSTED: 'Non approuvé',
};

const ORIGIN_LABELS = {
  LOCAL: 'Local',
  CONFIGURED: 'Configuré',
  DISCOVERED: 'Découvert',
};

const DELEGATION_STATES = {
  TASK_STATE_SUBMITTED: { tag: 'PENDING', label: 'Soumise' },
  TASK_STATE_WORKING: { tag: 'PENDING', label: 'En cours' },
  TASK_STATE_INPUT_REQUIRED: { tag: 'WARNING', label: 'Précision requise' },
  TASK_STATE_AUTH_REQUIRED: { tag: 'WARNING', label: 'Autorisation requise' },
  TASK_STATE_COMPLETED: { tag: 'OK', label: 'Terminée' },
  TASK_STATE_CANCELED: { tag: 'UNKNOWN', label: 'Annulée' },
  TASK_STATE_FAILED: { tag: 'ERROR', label: 'Échec' },
  TASK_STATE_REJECTED: { tag: 'ERROR', label: 'Refusée' },
  TASK_STATE_UNSPECIFIED: { tag: 'UNKNOWN', label: 'État inconnu' },
};

let replyingDelegationId = null;

export async function agents() {
  const host = $('#a2a-agents');
  if (!host) return;
  await render(host, () => api(AGENTS_BASE).catch((error) => {
    if (error.status === 404) return [];
    throw error;
  }), renderAgents);
}

function renderAgents(list) {
  if (!list.length) {
    return empty('Aucun agent A2A enregistré.',
      'Enregistrez un pair A2A v1.0.1 puis approuvez-le explicitement avant toute délégation.',
      { label: 'Enregistrer un agent A2A', onClick: openRegisterDialog });
  }
  const grid = el('div', 'servers-grid');
  list.forEach((agent) => grid.append(agentCard(agent)));
  return grid;
}

function agentCard(agent) {
  const card = el('article', 'server');
  if (!agent.enabled || !agent.approved) card.classList.add('disabled');

  const head = el('header');
  head.append(el('h3', null, agent.name || agent.id));
  if (agent.approved && agent.enabled) {
    head.append(stateTag('OK', 'Approuvé'));
  } else if (!agent.approved) {
    head.append(stateTag('WARNING', 'En attente d’approbation'));
  } else {
    head.append(stateTag('UNKNOWN', 'Révoqué'));
  }
  if (agent.circuitBreakerState) {
    head.append(circuitStateTag(agent.circuitBreakerState,
      `Disjoncteur A2A : ${circuitLabel(agent.circuitBreakerState)}`));
  }
  card.append(head);

  const meta = [agent.id, agent.endpoint, agent.protocolVersion ? `A2A ${agent.protocolVersion}` : null]
    .filter(Boolean).join(' · ');
  card.append(el('p', 'muted', meta));
  if (agent.description) card.append(el('p', 'hint', agent.description));

  const flags = el('div', 'server-flags');
  flags.append(el('span', 'badge', ORIGIN_LABELS[agent.origin] || agent.origin || 'Configuré'));
  flags.append(el('span', 'badge', TRUST_LABELS[agent.trustLevel] || agent.trustLevel || 'Non approuvé'));
  if (agent.hasBearerToken) flags.append(el('span', 'badge', 'Bearer chiffré'));
  if (agent.allowedSkills?.length) {
    flags.append(el('span', 'badge', `${agent.allowedSkills.length} compétence(s) autorisée(s)`));
  }
  if (agent.cardFetchedAt) {
    flags.append(el('span', 'badge', `Carte lue ${stamp(agent.cardFetchedAt)}`));
  }
  card.append(flags);

  const declared = agent.skills || [];
  if (declared.length) {
    const list = el('ul', 'tool-list');
    declared.forEach((skill) => {
      const item = el('li');
      const allowed = !agent.allowedSkills?.length || agent.allowedSkills.includes(skill.id);
      const row = el('div', 'a2a-skill-row');
      row.append(el('span', 'name', skill.name || skill.id));
      if (skill.description) row.append(el('span', 'desc', skill.description));
      row.append(el('span', 'muted', allowed ? 'Autorisée' : 'Non autorisée'));
      item.append(row);
      list.append(item);
    });
    card.append(list);
  }

  const actions = el('div', 'server-actions');

  const refreshBtn = el('button', 'ghost', 'Lire la carte');
  refreshBtn.type = 'button';
  refreshBtn.setAttribute('aria-label', `Lire l'Agent Card de ${agent.id}`);
  refreshBtn.addEventListener('click', () => busy(refreshBtn, async () => {
    try {
      await api(`${AGENTS_BASE}/${encodeURIComponent(agent.id)}/refresh`, { method: 'POST' });
      toast(`Agent Card A2A actualisée pour « ${agent.id} ».`);
      await agents();
    } catch (error) { report(error); }
  }));
  actions.append(refreshBtn);

  if (!agent.approved || !agent.enabled) {
    const approveBtn = el('button', 'ghost', 'Approuver');
    approveBtn.type = 'button';
    approveBtn.setAttribute('aria-label', `Approuver l'agent A2A ${agent.id}`);
    approveBtn.addEventListener('click', () => busy(approveBtn, async () => {
      const accepted = await confirmAction({
        title: `Approuver l’agent A2A « ${agent.id} »`,
        accept: 'Approuver cet agent',
        lines: [
          ['Endpoint', agent.endpoint],
          ['Niveau de confiance', 'Externe approuvé (APPROVED_EXTERNAL)'],
          ['Conséquence', 'Autorise Argos Supervisor à déléguer des requêtes en lecture à cet agent sous contrôle anti-boucles et disjoncteur dédié.'],
        ],
      });
      if (!accepted) return;
      try {
        const skills = (agent.skills || []).map((s) => s.id).filter(Boolean);
        await api(`${AGENTS_BASE}/${encodeURIComponent(agent.id)}/approve`, {
          method: 'POST',
          body: { trustLevel: 'APPROVED_EXTERNAL', allowedSkills: skills },
        });
        toast(`Agent A2A « ${agent.id} » approuvé.`);
        await agents();
      } catch (error) { report(error); }
    }));
    actions.append(approveBtn);
  } else {
    const revokeBtn = el('button', 'ghost', 'Révoquer');
    revokeBtn.type = 'button';
    revokeBtn.setAttribute('aria-label', `Révoquer l'agent A2A ${agent.id}`);
    revokeBtn.addEventListener('click', () => busy(revokeBtn, async () => {
      const accepted = await confirmAction({
        title: `Révoquer l’agent A2A « ${agent.id} »`,
        accept: 'Révoquer',
        lines: [
          ['Endpoint', agent.endpoint],
          ['Conséquence', 'Bloque immédiatement toute nouvelle délégation vers cet agent sans supprimer son entrée.'],
        ],
      });
      if (!accepted) return;
      try {
        await api(`${AGENTS_BASE}/${encodeURIComponent(agent.id)}/revoke`, { method: 'POST' });
        toast(`Agent A2A « ${agent.id} » révoqué.`);
        await agents();
      } catch (error) { report(error); }
    }));
    actions.append(revokeBtn);
  }

  const deleteBtn = el('button', 'ghost danger', 'Supprimer');
  deleteBtn.type = 'button';
  deleteBtn.setAttribute('aria-label', `Supprimer l'agent A2A ${agent.id}`);
  deleteBtn.addEventListener('click', () => busy(deleteBtn, async () => {
    const accepted = await confirmAction({
      title: `Supprimer l’agent A2A « ${agent.id} »`,
      accept: 'Supprimer définitivement',
      lines: [
        ['Endpoint', agent.endpoint],
        ['Conséquence', 'Retire cet agent et son secret chiffré du registre Argos Supervisor.'],
      ],
    });
    if (!accepted) return;
    try {
      await api(`${AGENTS_BASE}/${encodeURIComponent(agent.id)}`, { method: 'DELETE' });
      toast(`Agent A2A « ${agent.id} » supprimé.`);
      await agents();
    } catch (error) { report(error); }
  }));
  actions.append(deleteBtn);

  card.append(actions);
  return card;
}

export async function delegations() {
  const host = $('#a2a-delegations');
  if (!host) return;
  await render(host, () => api(DELEGATIONS_BASE).catch((error) => {
    if (error.status === 404) return [];
    throw error;
  }), renderDelegations);
}

function renderDelegations(list) {
  if (!list.length) {
    return empty('Aucune délégation A2A enregistrée pour votre locataire.');
  }
  const stack = el('div', 'stack');
  list.forEach((item) => stack.append(delegationCard(item)));
  return stack;
}

function delegationCard(item) {
  const card = el('article', 'server');
  const metaState = DELEGATION_STATES[item.state] || DELEGATION_STATES.TASK_STATE_UNSPECIFIED;

  const head = el('header');
  head.append(el('h3', null, `Agent ${item.agentId}`), stateTag(metaState.tag, metaState.label));
  card.append(head);

  const info = [
    `Délégation ${item.id}`,
    item.remoteTaskId ? `Tâche distante ${item.remoteTaskId}` : null,
    item.updatedAt ? stamp(item.updatedAt) : null,
  ].filter(Boolean).join(' · ');
  card.append(el('p', 'muted', info));

  if (item.inputMessage) {
    card.append(el('p', null, item.inputMessage));
  }
  if (item.statusMessage) {
    const details = el('details');
    details.append(el('summary', null, 'Réponse distante (contenu non fiable)'));
    details.append(el('pre', 'dump', item.statusMessage));
    if (item.evidenceHash) {
      details.append(el('p', 'hint', `Empreinte SHA-256 : ${item.evidenceHash}`));
    }
    card.append(details);
  }

  const actions = el('div', 'server-actions');
  const isTerminal = ['TASK_STATE_COMPLETED', 'TASK_STATE_FAILED', 'TASK_STATE_CANCELED', 'TASK_STATE_REJECTED']
    .includes(item.state);

  if (!isTerminal) {
    const pollBtn = el('button', 'ghost', 'Actualiser l’état');
    pollBtn.type = 'button';
    pollBtn.setAttribute('aria-label', `Actualiser l'état de la délégation ${item.id}`);
    pollBtn.addEventListener('click', () => busy(pollBtn, async () => {
      try {
        await api(`${DELEGATIONS_BASE}/${encodeURIComponent(item.id)}/poll`, { method: 'POST' });
        toast('État de la délégation mis à jour.');
        await delegations();
      } catch (error) { report(error); }
    }));
    actions.append(pollBtn);
  }

  if (item.state === 'TASK_STATE_INPUT_REQUIRED') {
    const replyBtn = el('button', 'primary', 'Répondre');
    replyBtn.type = 'button';
    replyBtn.setAttribute('aria-label', `Répondre à la délégation ${item.id}`);
    replyBtn.addEventListener('click', () => openReplyDialog(item));
    actions.append(replyBtn);
  }

  if (!isTerminal) {
    const cancelBtn = el('button', 'ghost danger', 'Annuler');
    cancelBtn.type = 'button';
    cancelBtn.setAttribute('aria-label', `Annuler la délégation ${item.id}`);
    cancelBtn.addEventListener('click', () => busy(cancelBtn, async () => {
      const accepted = await confirmAction({
        title: `Annuler la délégation vers « ${item.agentId} »`,
        accept: 'Annuler cette délégation',
        lines: [
          ['Délégation', item.id],
          ['Conséquence', 'Envoie tasks/cancel à l’agent distant et marque la délégation comme annulée.'],
        ],
      });
      if (!accepted) return;
      try {
        await api(`${DELEGATIONS_BASE}/${encodeURIComponent(item.id)}/cancel`, { method: 'POST' });
        toast('Délégation A2A annulée.');
        await delegations();
      } catch (error) { report(error); }
    }));
    actions.append(cancelBtn);
  }

  if (actions.childNodes.length) card.append(actions);
  return card;
}

export async function metrics() {
  const host = $('#a2a-metrics');
  if (!host) return;
  await render(host, () => api(METRICS_BASE).catch((error) => {
    if (error.status === 404) return null;
    throw error;
  }), renderMetrics);
}

function renderMetrics(snapshot) {
  if (!snapshot) {
    return empty('Métriques A2A indisponibles.', 'Activez kex.agent.a2a.enabled pour suivre les échanges A2A.');
  }
  const frag = document.createDocumentFragment();
  const addTile = (label, value) => {
    const node = el('div', 'tile');
    node.append(el('div', 'label', label), el('div', 'value', String(value ?? 0)));
    frag.append(node);
  };
  addTile('Appels client A2A', snapshot.clientCalls);
  addTile('Erreurs client A2A', snapshot.clientErrors);
  addTile('Requêtes serveur A2A', snapshot.serverRequests);
  addTile('Erreurs serveur A2A', snapshot.serverErrors);
  addTile('Missions orchestrées', snapshot.missionsExecuted);
  addTile('Missions complètes', snapshot.missionsComplete);
  return frag;
}

function openRegisterDialog() {
  const dialog = $('#add-a2a-agent');
  if (!dialog) return;
  $('#add-a2a-form').reset();
  dialog.showModal();
  $('#a2a-agent-id').focus();
}

function openDiscoverDialog() {
  const dialog = $('#discover-a2a-agents');
  if (!dialog) return;
  $('#discover-a2a-form').reset();
  $('#a2a-discover-results')?.replaceChildren();
  dialog.showModal();
  $('#a2a-discover-endpoints').focus();
}

function renderDiscoveryCandidates(candidates) {
  const host = $('#a2a-discover-results');
  if (!host) return;
  host.replaceChildren();
  if (!candidates?.length) {
    host.append(el('p', 'muted', 'Aucun candidat retourné.'));
    return;
  }
  candidates.forEach((candidate) => {
    const row = el('div', 'confirm-row');
    const ok = candidate.status === 'REGISTERED';
    const known = candidate.status === 'ALREADY_KNOWN';
    row.append(
      stateTag(ok || known ? 'WARNING' : 'ERROR', ok ? 'Enregistré (UNTRUSTED)' : known ? 'Déjà au registre' : 'Rejeté'),
      el('span', 'label mono', candidate.agentId || candidate.endpoint),
      el('span', 'value muted', [candidate.endpoint, candidate.protocolVersion, candidate.reason].filter(Boolean).join(' · ')),
    );
    host.append(row);
  });
}

function openReplyDialog(item) {
  const dialog = $('#a2a-reply-dialog');
  if (!dialog) return;
  replyingDelegationId = item.id;
  $('#a2a-reply-label').textContent = `Précision demandée par l’agent « ${item.agentId} » : ${item.statusMessage || 'sans détail'}`;
  $('#a2a-reply-form').reset();
  dialog.showModal();
  $('#a2a-reply-message').focus();
}

export function wire() {
  const addDialog = $('#add-a2a-agent');
  $('#open-add-a2a')?.addEventListener('click', openRegisterDialog);
  $('#cancel-add-a2a')?.addEventListener('click', () => addDialog?.close());
  $('#add-a2a-form')?.addEventListener('submit', (event) => {
    event.preventDefault();
    const submitBtn = $('#submit-add-a2a');
    busy(submitBtn, async () => {
      try {
        const body = {
          id: $('#a2a-agent-id').value.trim(),
          name: $('#a2a-agent-name').value.trim() || null,
          description: $('#a2a-agent-description').value.trim() || null,
          endpoint: $('#a2a-agent-endpoint').value.trim(),
          origin: 'CONFIGURED',
          bearerToken: $('#a2a-agent-token').value || null,
        };
        await api(AGENTS_BASE, { method: 'POST', body });
        addDialog.close();
        toast(`Agent A2A « ${body.id} » enregistré (en attente d’approbation).`);
        await agents();
      } catch (error) { report(error); }
    });
  });

  const discoverDialog = $('#discover-a2a-agents');
  $('#open-discover-a2a')?.addEventListener('click', openDiscoverDialog);
  $('#cancel-discover-a2a')?.addEventListener('click', () => discoverDialog?.close());
  $('#discover-a2a-form')?.addEventListener('submit', (event) => {
    event.preventDefault();
    const submitBtn = $('#submit-discover-a2a');
    busy(submitBtn, async () => {
      try {
        const endpoints = $('#a2a-discover-endpoints').value
          .split(/\r?\n/)
          .map((line) => line.trim())
          .filter(Boolean);
        if (!endpoints.length) return;
        const reportData = await api(`${AGENTS_BASE}/discover`, {
          method: 'POST',
          body: { endpoints },
        });
        const candidates = reportData?.candidates || [];
        renderDiscoveryCandidates(candidates);
        const registered = candidates.filter((c) => c.status === 'REGISTERED').length;
        toast(`Découverte A2A terminée : ${registered} candidat(s) enregistré(s) en attente d’approbation.`);
        await agents();
      } catch (error) { report(error); }
    });
  });

  const replyDialog = $('#a2a-reply-dialog');
  $('#cancel-a2a-reply')?.addEventListener('click', () => replyDialog?.close());
  $('#a2a-reply-form')?.addEventListener('submit', (event) => {
    event.preventDefault();
    if (!replyingDelegationId) return;
    const submitBtn = $('#submit-a2a-reply');
    busy(submitBtn, async () => {
      try {
        const message = $('#a2a-reply-message').value.trim();
        await api(`${DELEGATIONS_BASE}/${encodeURIComponent(replyingDelegationId)}/input`, {
          method: 'POST',
          body: { message },
        });
        replyDialog.close();
        replyingDelegationId = null;
        toast('Réponse transmise à l’agent A2A.');
        await delegations();
      } catch (error) { report(error); }
    });
  });
}
