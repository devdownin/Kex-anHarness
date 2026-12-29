// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Coque du Control Center : en-tête d'état, pilotage de l'agent, routage et jeton.
// Aucun outillage de build : le projet est construit par Maven, ajouter npm ferait vivre deux
// chaînes pour une poignée de fichiers statiques.

import {
  $, DEFAULT_PERIOD, abortViewRequests, ago, api, featureApi, featureEnabled, confirmAction, credentials, drawerOpen, duration, el, onCredentialChange, onUnauthorized, operatorContext,
  params, refreshAge, refreshFreshnessTag, report, restoreDrawerFromUrl, setCycleGate, setOperatorContext, setParams, stamp, toast,
  viewName,
} from './core.js';
import * as a2a from './a2a.js';
import * as automations from './automations.js';
import * as channels from './channels.js';
import * as chat from './chat.js';
import * as forecasts from './forecasts.js';
import * as investigations from './investigations.js';
import * as kafka from './kafka.js';
import * as llm from './llm.js';
import * as mcpServer from './mcp-server.js';
import * as proposals from './proposals.js';
import * as skills from './skills.js';
import * as supervision from './supervision.js';
import * as tools from './tools.js';
import * as tasks from './tasks.js';
import * as topology from './topology.js';

const BASE = '/api/agent/supervision';
$('#refresh-forecasts').addEventListener('click', forecasts.view);

// Chargement paresseux (dynamic import) : AMIS ne pèse aucun octet tant que la vue n'est pas ouverte.
let amisModulePromise = null;
const loadAmis = () => (amisModulePromise ??= import('./amis.js'));
const loadAmisOverviewStrip = async () => {
  if (!(await featureEnabled('amis'))) return;
  const amis = await loadAmis();
  await amis.overviewHealthStrip('#overview-amis-strip');
};

// `scoped` : la vue filtre ce qu'elle affiche sur le contexte opérateur (processus, période). Les
// autres n'en lisent rien ; y afficher les deux listes laissait croire qu'elles filtraient, et
// poussait le contenu vers le bas pour rien.
const VIEWS = {
  tasks: { title: 'Tâches', load: () => Promise.all([tasks.view(), a2a.delegations()]) },
  investigations: { title: 'Investigations', load: investigations.view },
  forecasts: { title: 'Prévisions', load: forecasts.view },
  overview: { title: 'Centre d’opérations', load: () => Promise.all([supervision.overview(), investigations.dashboard(),
    kafka.flowMapView('#overview-flow-map', { compact: true }), kafka.clusterHealthBand('#overview-cluster'),
    loadAmisOverviewStrip()]),
    scoped: true },
  // Devenue le bloc Triage du Centre d'opérations : la route reste servie pour les liens existants,
  // et la navigation désigne le Centre d'opérations comme entrée courante.
  attention: { title: 'À traiter', load: supervision.attentionView, scoped: true, nav: 'overview' },
  incidents: { title: 'Incidents & anomalies', load: supervision.incidents, scoped: true },
  activity: { title: 'Activité', load: supervision.activity, scoped: true },
  // La gouvernance (charte, compétences) est une lecture indépendante de l'état de l'agent :
  // l'une ne doit pas retarder l'autre, comme pour la configuration plus bas.
  agent: { title: 'Agent & MCP', load: () => Promise.all([supervision.agent(), skills.governance(),
    automations.panel(), channels.status()]) },
  processes: { title: 'Applications & services', load: () => Promise.all([supervision.processes(), topology.services()]), scoped: true },
  decisions: { title: 'Décisions & approbations', load: () => Promise.all([supervision.decisions(), proposals.view()]),
    scoped: true },
  // La configuration réunit deux lectures indépendantes : les seuils, modifiables, et le modèle,
  // qui ne l'est pas. Un seul écran, deux requêtes — celle du modèle ne doit pas retarder les seuils.
  settings: {
    title: 'Paramètres',
    load: () => Promise.all([supervision.settings(), llm.view(), mcpServer.view()]),
  },
  // Un onglet d'Incidents & anomalies : la vue reste servie à son adresse, la navigation désigne Incidents.
  alerts: { title: 'Alertes', nav: 'incidents', load: supervision.alerts, scoped: true },
  audit: { title: 'Audit', load: supervision.audit, scoped: true },
  integrations: { title: 'Flux & intégrations', load: tools.integrationsView },
  monitoring: { title: 'Supervision AMIS', load: () => loadAmis().then((m) => m.view()) },
  knowledge: { title: 'Connaissance', load: tools.knowledgeView },
  system: { title: 'Système', load: tools.systemView },
  chat: { title: 'Conversation', load: chat.prefill },
};

/* ── En-tête ───────────────────────────────────────────────────────────── */

let status = null;

function renderStatus(next) {
  status = next;
  const state = supervision.agentState(next?.state);
  const pill = $('#agent-status');
  pill.dataset.state = next ? state.tag : 'unknown';
  // Glyphe et libellé en plus de la couleur : un état ne se transmet jamais par la teinte seule.
  pill.querySelector('.status-mark').textContent = state.mark;
  $('#agent-status-label').textContent = state.label;
  $('#toggle-pause').textContent = next?.paused ? 'Reprendre l’agent' : 'Pause agent';
  applyRunAvailability();

  const freshness = $('#freshness');
  // Le motif prime sur la fraîcheur : « DÉGRADÉ » sans explication envoie chercher la cause dans
  // les journaux, alors qu'elle est connue au moment où l'état est calculé.
  if (next?.stateReason && !next.lastCycleAt) {
    freshness.textContent = next.stateReason;
    freshness.dataset.state = 'unknown';
  } else if (!next?.lastCycleAt) {
    freshness.textContent = 'Aucune analyse exécutée';
    freshness.dataset.state = 'unknown';
  } else if (next.stateReason && !next.staleSince) {
    freshness.textContent = `${next.stateReason} — dernière analyse ${ago(next.lastCycleAt)}`;
    freshness.dataset.state = 'stale';
  } else if (next.staleSince) {
    // La fraîcheur est une règle P0 : des données vieilles de vingt minutes ressemblent à des
    // données fraîches, et c'est exactement ce qui fait rater une panne.
    freshness.textContent = `⚠ Données potentiellement obsolètes — dernière synchronisation ${ago(next.staleSince)}`;
    freshness.dataset.state = 'stale';
  } else {
    freshness.textContent = `Dernière analyse : ${ago(next.lastCycleAt)} (${stamp(next.lastCycleAt)})`;
    freshness.dataset.state = 'fresh';
  }
  // Tronqué sur une ligne en écran large : le texte entier reste au survol.
  freshness.title = freshness.textContent;
  // « détail dans le déroulé » n'était qu'une phrase : elle mène maintenant au déroulé.
  if (next?.state === 'ERROR') {
    const link = el('a', null, freshness.textContent);
    link.href = '#/audit';
    freshness.replaceChildren(link);
  }
}

/** @param background un sondage périodique ne notifie pas : la pastille d'état porte l'échec. */
async function refreshStatus(background = false) {
  try {
    renderStatus(await api(`${BASE}/status`));
  } catch (error) {
    renderStatus(null);
    if (!background && error.status !== 401) report(error);
  }
}

function renderBadges(data) {
  badge('#nav-pending', data?.pendingApprovals);
  badge('#nav-alerts', data?.anomaliesDetected);
  badge('#nav-attention', (data?.pendingApprovals || 0) + (data?.anomaliesDetected || 0));
  if (data?.agent) renderStatus(data.agent);
  renderOnboarding(data);
  syncOperatorContext(data);
  applyDashboardLayout();
  renderNotifications(data);
  renderSinceLastVisit(data);
  renderActionVerification(data);
  renderComparison(data);
}

/* ── Notifications et comparaison de cycles ──────────────────────────── */

let notificationItems = [];

function readJson(key, fallback) {
  try { return JSON.parse(localStorage.getItem(key)) ?? fallback; } catch { return fallback; }
}

function writeJson(key, value) {
  try { localStorage.setItem(key, JSON.stringify(value)); } catch { /* préférence locale facultative */ }
}

const VISIT_STORAGE = 'kex.agent.last-visit';
const visitBaseline = readJson(VISIT_STORAGE, null);
let latestVisitSnapshot = null;

function operationalSnapshot(data) {
  return {
    seenAt: new Date().toISOString(),
    cycleAt: data?.agent?.lastCycleAt || null,
    alerts: Object.fromEntries((data?.alerts || []).map((item) => [item.id, {
      title: item.title, processName: item.processName, severity: item.severity,
    }])),
    pending: Object.fromEntries((data?.pending || []).map((item) => [item.id, {
      action: item.action, processName: item.processName,
    }])),
    processes: Object.fromEntries((data?.processes || []).map((item) => [item.processId, {
      name: item.name, state: item.state,
    }])),
  };
}

function renderSinceLastVisit(data) {
  const host = $('#since-last-visit');
  if (!host) return;
  latestVisitSnapshot = operationalSnapshot(data);
  if (!visitBaseline?.seenAt) {
    host.hidden = true;
    return;
  }

  const previousAlerts = visitBaseline.alerts || {};
  const currentAlerts = latestVisitSnapshot.alerts;
  const previousPending = visitBaseline.pending || {};
  const currentPending = latestVisitSnapshot.pending;
  const newAlerts = Object.keys(currentAlerts).filter((id) => !previousAlerts[id]);
  const resolvedAlerts = Object.keys(previousAlerts).filter((id) => !currentAlerts[id]);
  const newPending = Object.keys(currentPending).filter((id) => !previousPending[id]);
  const changedProcesses = Object.entries(latestVisitSnapshot.processes).filter(([id, value]) =>
    visitBaseline.processes?.[id] && visitBaseline.processes[id].state !== value.state);

  $('#since-last-visit-time').textContent = `Dernière visite : ${stamp(visitBaseline.seenAt)}`;
  $('#since-last-visit-grid').replaceChildren(
    comparisonMetric('Nouvelles alertes', newAlerts.length, newAlerts.length ? 'WARNING' : 'OK'),
    comparisonMetric('Alertes résolues', resolvedAlerts.length, resolvedAlerts.length ? 'OK' : null),
    comparisonMetric('Nouvelles décisions', newPending.length, newPending.length ? 'PENDING' : null),
    comparisonMetric('États modifiés', changedProcesses.length, changedProcesses.length ? 'WARNING' : null),
  );
  const details = $('#since-last-visit-details');
  const lines = [
    ...newAlerts.slice(0, 3).map((id) => `Nouvelle alerte · ${currentAlerts[id].processName} · ${currentAlerts[id].title}`),
    ...resolvedAlerts.slice(0, 3).map((id) => `Résolue · ${previousAlerts[id].processName} · ${previousAlerts[id].title}`),
    ...newPending.slice(0, 3).map((id) => `À valider · ${currentPending[id].processName} · ${currentPending[id].action}`),
    ...changedProcesses.slice(0, 3).map(([id, value]) =>
      `${value.name || id} : ${visitBaseline.processes[id].state} → ${value.state}`),
  ];
  details.replaceChildren(...(lines.length
    ? lines.map((line) => el('li', null, line))
    : [el('li', 'muted', 'Aucun changement opérationnel depuis la dernière visite.')]));
  host.hidden = false;
}

function persistVisit() {
  if (latestVisitSnapshot) writeJson(VISIT_STORAGE, latestVisitSnapshot);
}
addEventListener('pagehide', persistVisit);
addEventListener('visibilitychange', () => {
  if (document.hidden) persistVisit();
});

function renderActionVerification(data) {
  const host = $('#action-verification');
  if (!host) return;
  const verification = readJson('kex.agent.action-verification', null);
  if (!verification?.before || !verification.processId) {
    host.hidden = true;
    return;
  }
  const process = (data?.processes || []).find((row) => row.processId === verification.processId);
  if (!process) {
    host.hidden = true;
    return;
  }

  const afterAlerts = (data?.alerts || []).filter((alert) => alert.processId === verification.processId);
  const freshAt = process.lastRun || data?.agent?.lastCycleAt;
  const measuredAfter = freshAt && new Date(freshAt).getTime() > new Date(verification.executedAt).getTime();
  $('#action-verification-title').textContent = verification.action;
  $('#action-verification-process').textContent = verification.processName || process.name;

  const verdict = $('#action-verification-verdict');
  const grid = $('#action-verification-grid');
  if (!measuredAfter) {
    verdict.dataset.state = 'PENDING';
    verdict.textContent = 'Vérification en attente d’une nouvelle mesure';
    grid.replaceChildren(
      comparisonMetric('État avant', verification.before.state),
      comparisonMetric('Alertes avant', verification.before.alertCount ?? verification.before.alertIds?.length ?? 0),
      comparisonMetric('Retard avant', duration(verification.before.delayMillis)),
    );
    host.hidden = false;
    return;
  }

  const rank = { OK: 0, UNKNOWN: 1, WARNING: 2, ERROR: 3 };
  const beforeRank = rank[verification.before.state] ?? 1;
  const afterRank = rank[process.state] ?? 1;
  const beforeAlerts = verification.before.alertCount ?? verification.before.alertIds?.length ?? 0;
  const afterAlertCount = afterAlerts.length;
  const beforeDelay = verification.before.delayMillis;
  const afterDelay = process.delayMillis;
  let label = 'Inchangé';
  let state = 'UNKNOWN';
  if (process.state === 'OK' && verification.before.state !== 'OK') {
    label = 'Résolu'; state = 'OK';
  } else if (afterRank < beforeRank || afterAlertCount < beforeAlerts
      || (beforeDelay != null && afterDelay != null && afterDelay < beforeDelay)) {
    label = 'Amélioré'; state = 'OK';
  } else if (afterRank > beforeRank || afterAlertCount > beforeAlerts
      || (beforeDelay != null && afterDelay != null && afterDelay > beforeDelay)) {
    label = 'Dégradé'; state = 'ERROR';
  }
  verdict.dataset.state = state;
  verdict.textContent = `${label} · mesuré ${ago(freshAt) || stamp(freshAt)}`;
  grid.replaceChildren(
    transitionMetric('État', verification.before.state, process.state),
    transitionMetric('Alertes', beforeAlerts, afterAlertCount),
    transitionMetric('Retard', duration(beforeDelay), duration(afterDelay)),
  );
  host.hidden = false;
}

function transitionMetric(label, before, after) {
  const node = el('div', 'comparison-metric verification-metric');
  node.append(el('span', null, label), el('strong', null, `${before ?? '—'} → ${after ?? '—'}`));
  return node;
}

function renderNotifications(data) {
  const read = new Set(readJson('kex.agent.notifications.read', []));
  const lastAction = readJson('kex.agent.last-action', null);
  notificationItems = [
    ...(data?.pending || []).map((item) => ({ id: `decision:${item.id}`, label: item.action,
      detail: `Décision à valider · ${item.processName}`, href: `#/decisions?decision=${encodeURIComponent(item.id)}` })),
    ...(data?.alerts || []).map((item) => ({ id: `alert:${item.id}`, label: item.title,
      detail: `Alerte ${item.severity === 'ERROR' ? 'critique' : 'active'} · ${item.processName}`,
      href: `#/alerts?alerte=${encodeURIComponent(item.id)}` })),
    ...(lastAction ? [{ id: `action:${lastAction.at}`, label: lastAction.message,
      detail: `Action terminée · ${ago(lastAction.at)}`, href: '#/audit' }] : []),
  ];
  const unread = notificationItems.filter((item) => !read.has(item.id)).length;
  $('#notification-count').textContent = String(unread);
  $('#notification-count').hidden = unread === 0;
  const list = $('#notifications-list');
  list.replaceChildren(...notificationItems.map((item) => {
    const link = el('a', read.has(item.id) ? 'notification-item read' : 'notification-item');
    link.href = item.href;
    link.append(el('strong', null, item.label), el('span', 'muted', item.detail));
    link.addEventListener('click', () => $('#notifications').close());
    return link;
  }));
  if (!notificationItems.length) list.append(el('p', 'state empty', 'Aucune notification active.'));
}

function renderComparison(data) {
  if (!data?.agent?.lastCycleAt) return;
  const previous = readJson('kex.agent.previous-cycle', null);
  const currentCycle = {
    at: data.agent.lastCycleAt,
    alerts: (data.alerts || []).map((item) => item.id),
    processes: Object.fromEntries((data.processes || []).map((item) => [item.processId, item.state])),
  };
  if (previous?.at && previous.at !== currentCycle.at) {
    const previousAlerts = previous.alerts || [];
    const newAlerts = currentCycle.alerts.filter((id) => !previousAlerts.includes(id)).length;
    const resolved = previousAlerts.filter((id) => !currentCycle.alerts.includes(id)).length;
    const changed = Object.entries(currentCycle.processes)
      .filter(([id, state]) => previous.processes?.[id] && previous.processes[id] !== state).length;
    $('#comparison-grid').replaceChildren(
      comparisonMetric('Nouvelles alertes', newAlerts, newAlerts ? 'WARNING' : 'OK'),
      comparisonMetric('Alertes résolues', resolved, resolved ? 'OK' : null),
      comparisonMetric('États modifiés', changed, changed ? 'WARNING' : null),
    );
    $('#comparison-time').textContent = stamp(previous.at);
    $('#cycle-comparison').hidden = false;
  }
  if (!previous || previous.at !== currentCycle.at) writeJson('kex.agent.previous-cycle', currentCycle);
}

function comparisonMetric(label, value, state) {
  const node = el('div', 'comparison-metric');
  if (state) node.dataset.state = state;
  node.append(el('strong', null, value), el('span', null, label));
  return node;
}

let capabilityProbe = null;
let capabilityProbeAt = 0;
// Pourquoi un cycle ne peut pas aboutir maintenant, `null` s'il le peut. Calculé avec la mise en
// route : « Exécuter maintenant » restait le bouton principal, vert, sur une installation sans
// processus ni serveur joignable — un clic qui ne pouvait qu'échouer, ou ne rien analyser.
let cycleBlocker = null;

async function platformCapabilities() {
  if (capabilityProbe && Date.now() - capabilityProbeAt < 30_000) return capabilityProbe;
  const [mcp, automations, kafka, model] = await Promise.all([
    // `initialized` et non le simple nombre de connexions : une connexion déclarée mais injoignable
    // cochait l'étape, et la mise en route se disait presque terminée au-dessus d'un agent aveugle.
    // La lecture tente le handshake de chaque connexion en attente, donc `false` veut dire injoignable.
    api('/api/agent/mcp/servers')
      .then((rows) => ({
        supported: true,
        ready: rows.some((row) => row.initialized),
        declared: rows.length,
        unreachable: rows.filter((row) => !row.initialized).map((row) => row.connection),
        reasons: rows.filter((row) => !row.initialized && row.outage?.message)
          .map((row) => `${row.connection} (${row.outage.message})`),
      }))
      .catch(() => ({ supported: true, ready: false, declared: 0, unreachable: [] })),
    featureApi('automations', '/api/agent/automations').then((rows) => ({ supported: true, ready: rows.length > 0 }))
      .catch((error) => ({ supported: error.status !== 404, ready: false })),
    api('/api/agent/kafka/topics').then((value) => ({ supported: true, ready: !value?.unavailable }))
      .catch(() => ({ supported: true, ready: false })),
    // `apiKeyPresent` vaut null quand la configuration du fournisseur n'est pas lisible ici : une
    // clé inconnue n'est pas une clé absente, elle ne bloque rien.
    api('/api/agent/llm')
      .then((view) => ({ ready: view?.apiKeyPresent !== false, variable: view?.apiKeyVariable || 'la clé du fournisseur' }))
      .catch(() => ({ ready: true, variable: null })),
  ]);
  capabilityProbe = { mcp, automations, kafka, model };
  capabilityProbeAt = Date.now();
  return capabilityProbe;
}

/** Le motif du blocage et le geste qui le lève — celui que la mise en route propose à la même étape. */
function gateFor(data, capabilities) {
  if (!capabilities.model.ready) return { blocker: `Aucune clé pour le modèle : définir ${capabilities.model.variable}`,
    fix: { label: 'Fournir la clé du modèle', href: '#/settings' } };
  if (!capabilities.mcp.ready) return { blocker: 'Aucun serveur MCP joignable : l’agent ne pourrait rien lire',
    fix: { label: 'Joindre un serveur MCP', href: mcpStep(capabilities.mcp).href } };
  if (!(data.processesMonitored > 0)) return { blocker: 'Aucun processus déclaré : un cycle n’aurait rien à analyser',
    fix: { label: 'Préparer un processus', href: '#/chat?creation=process' } };
  return { blocker: null, fix: null };
}

function applyRunAvailability() {
  const button = $('#run-cycle');
  if (!button || button.textContent === 'Analyse en cours…') return;
  button.disabled = Boolean(status?.paused || status?.analysing || cycleBlocker);
  // La raison voyage avec le bouton désactivé : un bouton grisé sans motif fait chercher une panne.
  if (cycleBlocker) {
    button.title = cycleBlocker;
    button.setAttribute('aria-description', cycleBlocker);
  } else {
    button.removeAttribute('title');
    button.removeAttribute('aria-description');
  }
}

function mcpStep(mcp) {
  if (!mcp.declared) {
    return { detail: 'Aucune connexion déclarée.', href: '#/integrations?onglet=mcp' };
  }
  const names = mcp.unreachable.join(', ');
  return {
    detail: mcp.reasons?.length === mcp.unreachable.length
      ? `Indisponible : ${mcp.reasons.join(' ; ')}.`
      : `Injoignable : ${names}. Vérifier son URL, son jeton et que le serveur tourne.`,
    // Un seul serveur en cause : la page s'ouvre filtrée sur sa fiche, pas sur la liste entière.
    href: mcp.unreachable.length === 1
      ? `#/integrations?q=${encodeURIComponent(mcp.unreachable[0])}`
      : '#/integrations?onglet=mcp',
  };
}

// Déplié à la demande pendant une urgence, le reste jusqu'au rechargement de la page.
let onboardingExpanded = false;

async function renderOnboarding(data) {
  const host = $('#onboarding');
  if (!host || !data) return;
  const capabilities = await platformCapabilities();
  const gate = gateFor(data, capabilities);
  cycleBlocker = gate.blocker;
  setCycleGate(gate);
  applyRunAvailability();
  const mcp = mcpStep(capabilities.mcp);
  // Ordre de dépendance : chaque étape suppose les précédentes. Le cycle vient après tout ce qui
  // le rend possible, et son bouton porte le même blocage que celui de l'en-tête.
  const steps = [
    { done: Boolean(credentials.get()), label: 'Connecter le jeton API', action: openCredentials },
    { done: capabilities.model.ready, label: 'Fournir la clé du modèle',
      detail: `Définir ${capabilities.model.variable} puis redémarrer l’agent.`, href: '#/settings' },
    { done: capabilities.mcp.ready, label: 'Joindre un serveur MCP', detail: mcp.detail, href: mcp.href },
    // L'assistant guidé, comme partout ailleurs dans la console : #/settings menait à un écran de
    // préférences où aucun processus ne se déclare.
    { done: data.processesMonitored > 0, label: 'Déclarer les processus surveillés',
      detail: 'Sans processus, un cycle n’a rien à analyser.', href: '#/chat?creation=process' },
    { done: Boolean(data.agent?.lastCycleAt), label: 'Exécuter le premier cycle', action: runCycle,
      blocked: cycleBlocker },
    { done: capabilities.kafka.ready, label: 'Connecter Kafka',
      detail: 'Topics et lag se lisent par le serveur MCP d’Argos Explorer.', href: '#/integrations?onglet=mcp' },
    ...(capabilities.automations.supported
      ? [{ done: capabilities.automations.ready, label: 'Créer une première automatisation',
        detail: 'Une règle qui agit d’elle-même sur un signal récurrent.', href: '#/agent' }]
      : []),
  ];
  const incomplete = steps.filter((step) => !step.done);
  host.hidden = incomplete.length === 0;
  if (host.hidden) return;
  // Une anomalie ou une approbation en attente passe avant la configuration : l'encart, qui tenait
  // le haut du Centre d'opérations, repoussait la situation sous la ligne de flottaison.
  const urgent = (data.anomaliesDetected || 0) + (data.pendingApprovals || 0) > 0;
  const collapsed = urgent && !onboardingExpanded;
  host.dataset.collapsed = String(collapsed);
  const toggle = $('#onboarding-toggle');
  toggle.hidden = !urgent;
  toggle.textContent = collapsed ? 'Afficher les étapes' : 'Replier';
  toggle.setAttribute('aria-expanded', String(!collapsed));
  toggle.onclick = () => {
    onboardingExpanded = collapsed;
    renderOnboarding(supervision.current());
  };
  // « 3/6 » se lisait aussi bien « trois faites » que « trois restantes » au-dessus des trois étapes
  // affichées ; et les étapes faites disparaissaient sans trace.
  const done = steps.filter((step) => step.done);
  $('#onboarding-progress').textContent = `${done.length} ${done.length > 1 ? 'étapes faites' : 'étape faite'} sur ${steps.length}`;
  const list = $('#onboarding-steps');
  list.replaceChildren(...incomplete.map((step, index) => {
    const item = el('div', 'onboarding-step');
    const text = el('span', 'onboarding-text');
    text.append(el('span', 'strong', step.label));
    const detail = step.blocked || step.detail;
    if (detail) text.append(el('span', 'hint', detail));
    item.append(el('span', 'onboarding-mark', String(index + 1)), text);
    const action = el(step.href ? 'a' : 'button', 'ghost', step.action === runCycle ? 'Lancer' : 'Configurer');
    if (step.href) action.href = step.href;
    else {
      action.type = 'button';
      action.disabled = Boolean(step.blocked);
      action.addEventListener('click', step.action);
    }
    item.append(action);
    return item;
  }));
  if (done.length) {
    const recap = el('details', 'onboarding-done');
    recap.append(el('summary', null, `Déjà fait (${done.length})`));
    const list = el('ul');
    done.forEach((step) => list.append(el('li', null, `✓ ${step.label}`)));
    recap.append(list);
    $('#onboarding-steps').append(recap);
  }
}

function badge(selector, count) {
  const node = $(selector);
  node.textContent = String(count ?? 0);
  node.hidden = !count;
}

/* ── Contexte opérateur et tableau de bord ───────────────────────────── */

// Synthèse, puis triage, puis anticipation : l'ordre de lecture de la règle des trois secondes.
// Jusqu'aux risques, tout tient sur un écran de 1440 × 900 ; le reste se lit en défilant.
const DASHBOARD_DEFAULT = ['onboarding', 'hero', 'kpis', 'incidents', 'verification', 'operations', 'flows', 'forecasts', 'brief',
  'investigations', 'visit', 'comparison', 'timeline'];
// Les blocs qui partagent une rangée dans la grille du grand écran (console.css, 1360 px et plus).
const DASHBOARD_SHARED = new Set(['operations', 'flows', 'forecasts', 'brief', 'investigations', 'timeline']);
const DASHBOARD_LABELS = {
  hero: 'Synthèse globale', kpis: 'Indicateurs clés', flows: 'Carte des flux', onboarding: 'Configuration restante',
  forecasts: 'Risques à venir', investigations: 'Investigations',
  visit: 'Depuis ma dernière visite', incidents: 'Incidents', verification: 'Vérification après action',
  comparison: 'Comparaison de cycles', brief: 'Synthèse de l’agent',
  operations: 'Processus et décisions', timeline: 'Dernier cycle',
};

/**
 * L'ordre a sa propre clé : la disposition enregistrée était relue dans l'ordre par défaut, si bien
 * que les flèches de « Personnaliser » ne déplaçaient rien. Les dispositions d'alors portent un ordre
 * que personne n'a jamais vu appliqué ; seule leur visibilité et leur largeur comptent.
 */
function dashboardOrder() {
  const saved = readJson('kex.agent.dashboard-order', null);
  if (!Array.isArray(saved)) return DASHBOARD_DEFAULT;
  const order = [...new Set(saved)].filter((id) => DASHBOARD_DEFAULT.includes(id));
  // Un bloc arrivé depuis se place après son voisin par défaut, pas au bout de la page.
  DASHBOARD_DEFAULT.forEach((id, index) => {
    if (!order.includes(id)) order.splice(index ? order.indexOf(DASHBOARD_DEFAULT[index - 1]) + 1 : 0, 0, id);
  });
  return order;
}

function dashboardLayout() {
  const saved = readJson('kex.agent.dashboard-layout', null);
  const known = new Map((saved || []).map((item) => [item.id, item]));
  return dashboardOrder().map((id) => known.get(id) || { id, visible: true });
}

function moveDashboardBlock(layout, from, to) {
  [layout[from], layout[to]] = [layout[to], layout[from]];
  writeJson('kex.agent.dashboard-order', layout.map((item) => item.id));
  saveDashboardLayout(layout);
}

function saveDashboardLayout(layout) {
  writeJson('kex.agent.dashboard-layout', layout);
  applyDashboardLayout();
  renderDashboardCustomizer();
}

function applyDashboardLayout() {
  const layout = dashboardLayout();
  // Rangs pairs pour les blocs : la barre des filtres se glisse juste après la mise en route quand
  // celle-ci ouvre le tableau de bord, et tout en haut sinon. Placée d'office en tête, elle passait
  // au-dessus des « Premiers pas » qu'elle ne concerne pas.
  layout.forEach((item, index) => {
    const node = document.querySelector(`#view-overview [data-dashboard-block="${item.id}"]`);
    if (!node) return;
    node.style.order = String(2 * index + 2);
    node.classList.toggle('dashboard-user-hidden', !item.visible);
    node.classList.toggle('dashboard-wide', Boolean(item.wide));
  });
  const toolbar = $('#view-overview .overview-customizer');
  if (toolbar) toolbar.style.order = layout[0]?.id === 'onboarding' ? '3' : '1';
}

function renderDashboardCustomizer() {
  const host = $('#dashboard-customizer-panel');
  if (!host) return;
  const layout = dashboardLayout();
  host.replaceChildren(...layout.map((item, index) => {
    const row = el('div', 'dashboard-customizer-row');
    const label = el('label', 'choice');
    const checkbox = document.createElement('input');
    checkbox.type = 'checkbox'; checkbox.checked = item.visible;
    checkbox.addEventListener('change', () => {
      layout[index].visible = checkbox.checked;
      saveDashboardLayout(layout);
    });
    label.append(checkbox, el('span', null, DASHBOARD_LABELS[item.id] || item.id));
    const actions = el('span', 'dashboard-order-actions');
    const up = el('button', 'ghost compact', '↑'); up.type = 'button'; up.disabled = index === 0;
    const down = el('button', 'ghost compact', '↓'); down.type = 'button'; down.disabled = index === layout.length - 1;
    up.setAttribute('aria-label', `Monter ${DASHBOARD_LABELS[item.id]}`);
    down.setAttribute('aria-label', `Descendre ${DASHBOARD_LABELS[item.id]}`);
    up.addEventListener('click', () => moveDashboardBlock(layout, index, index - 1));
    down.addEventListener('click', () => moveDashboardBlock(layout, index, index + 1));
    actions.append(up, down);
    // Seuls les blocs qui partagent une rangée sur grand écran ont une largeur à choisir.
    if (DASHBOARD_SHARED.has(item.id)) {
      const wide = el('button', 'ghost compact', '⇔'); wide.type = 'button';
      wide.setAttribute('aria-pressed', String(Boolean(item.wide)));
      wide.setAttribute('aria-label', `Pleine largeur pour ${DASHBOARD_LABELS[item.id]}`);
      wide.title = 'Pleine largeur sur grand écran';
      wide.addEventListener('click', () => {
        layout[index].wide = !layout[index].wide;
        saveDashboardLayout(layout);
      });
      actions.prepend(wide);
    }
    row.append(label, actions); return row;
  }));
}

function syncOperatorContext(data) {
  const select = $('#context-process');
  if (!select || !data?.processes) return;
  const current = operatorContext();
  const existing = new Map([...select.options].map((option) => [option.value, option]));
  for (const process of data.processes) {
    const known = existing.get(process.processId);
    // Une option posée avant la lecture des processus prend ici son vrai nom.
    if (known) { known.textContent = process.name || process.processId; continue; }
    const option = document.createElement('option');
    option.value = process.processId; option.textContent = process.name || process.processId;
    select.append(option);
  }
  showContextProcess(current.process);
  $('#context-period').value = current.period || DEFAULT_PERIOD;
}

/**
 * Affiche le processus du contexte même avant que la liste des processus soit lue. Audit ou
 * Décisions ouverts à froid filtraient sur un processus tandis que la liste, encore vide, affichait
 * « Tous » : un filtre actif doit toujours se lire, quitte à n'en montrer que l'identifiant.
 */
function showContextProcess(process) {
  const select = $('#context-process');
  if (process && ![...select.options].some((option) => option.value === process)) {
    const option = document.createElement('option');
    option.value = process; option.textContent = process;
    select.append(option);
  }
  select.value = process || '';
}

/* ── Contexte dans l'adresse ─────────────────────────────────────────────
   Un lien partagé doit rouvrir la même vue filtrée : la période et le processus voyagent dans le
   hash (`periode`, `perimetre` — `processus` est déjà la clef du tiroir d'un processus). Seul un
   contexte différent du défaut s'écrit, pour ne pas allonger chaque adresse d'un filtre neutre. */

const PERIODS = new Set(['15m', '1h', '6h', '24h', '7d', 'all']);

/** Vrai quand l'adresse imposait un autre contexte que celui mémorisé : la vue doit être relue. */
function applyContextFromUrl() {
  const query = params();
  const current = operatorContext();
  const changes = {};
  const period = query.get('periode');
  if (period && PERIODS.has(period) && period !== current.period) changes.period = period;
  if (query.has('perimetre') && query.get('perimetre') !== current.process) changes.process = query.get('perimetre');
  if (!Object.keys(changes).length) return false;
  setOperatorContext(changes);
  return true;
}

function writeContextToUrl() {
  if (!VIEWS[currentView()]?.scoped) return;
  const context = operatorContext();
  setParams({ periode: context.period === DEFAULT_PERIOD ? null : context.period, perimetre: context.process || null });
}

/** Le contexte se lit sous le titre de la vue qui l'applique, comme ses autres filtres. */
function placeOperatorContext(view) {
  const context = $('#operator-context');
  context.hidden = !VIEWS[view].scoped;
  if (context.hidden) return;
  // Sous les onglets quand la vue en a : ils choisissent la liste, le contexte la filtre.
  const heading = $(`#view-${view} > .view-tabs`) || $(`#view-${view} > .workspace-heading`);
  if (heading) heading.after(context);
  // La Vue d'ensemble n'a pas d'en-tête de page : les filtres partagent la ligne de « Personnaliser ».
  else $(`#view-${view} .overview-customizer`)?.prepend(context);
}

function wireOperatorContext() {
  const current = operatorContext();
  showContextProcess(current.process);
  $('#context-period').value = current.period || DEFAULT_PERIOD;
  $('#context-process').addEventListener('change', (event) => {
    setOperatorContext({ process: event.target.value });
    writeContextToUrl();
    reload();
  });
  $('#context-period').addEventListener('change', (event) => {
    setOperatorContext({ period: event.target.value });
    writeContextToUrl();
    reload();
  });
  $('#context-reset').addEventListener('click', () => {
    setOperatorContext({ process: '', period: DEFAULT_PERIOD });
    writeContextToUrl();
    // Les listes suivent même sans instantané : syncOperatorContext n'agit qu'une fois les processus
    // lus, et « Réinitialiser » laissait l'ancienne période affichée sur Audit ou Décisions.
    $('#context-process').value = '';
    $('#context-period').value = DEFAULT_PERIOD;
    syncOperatorContext(supervision.current());
    reload();
  });
  renderDashboardCustomizer();
  applyDashboardLayout();
}

/* ── Pilotage ──────────────────────────────────────────────────────────── */

async function runCycle() {
  // La palette de commandes et la mise en route appellent aussi cette fonction : le motif est dit
  // là aussi, plutôt que de lancer un cycle qui ne peut qu'échouer.
  if (cycleBlocker) {
    toast(`Analyse impossible pour l’instant — ${cycleBlocker}.`);
    return;
  }
  const button = $('#run-cycle');
  button.disabled = true;
  button.textContent = 'Analyse en cours…';
  const stopProgress = pollCycleProgress();
  try {
    const report_ = await api(`${BASE}/cycles`, { method: 'POST' });
    toast(`Cycle terminé : ${report_.anomaliesDetected} anomalie(s), ${report_.pendingApprovals} à valider.`);
    await supervision.overview();
    await refreshStatus();
  } catch (error) {
    report(error);
    await refreshStatus();
  } finally {
    stopProgress();
    supervision.liveCycle(null);
    button.textContent = 'Exécuter maintenant';
    applyRunAvailability();
  }
}

function pollCycleProgress() {
  let active = true;
  const read = async () => {
    try {
      const progress = await api(`${BASE}/cycles/current`);
      if (active && progress) supervision.liveCycle(progress);
    } catch {
      // Le POST principal porte l'échec ; un sondage d'affichage ne crée pas un second message.
    }
  };
  read();
  const timer = setInterval(read, 700);
  return () => {
    active = false;
    clearInterval(timer);
  };
}

async function togglePause() {
  const paused = Boolean(status?.paused);
  if (!paused) {
    const confirmed = await confirmAction({
      title: 'Confirmer la mise en pause',
      accept: 'Confirmer la mise en pause',
      lines: [
        ['Effet', 'Aucune analyse ne sera exécutée tant que l’agent n’aura pas été repris.'],
        ['Détection', 'Les anomalies survenant pendant la pause ne seront pas détectées.'],
        ['Validations', 'Les demandes déjà en attente expirent normalement.'],
      ],
    });
    if (!confirmed) return;
  }
  try {
    renderStatus(await api(`${BASE}/${paused ? 'resume' : 'pause'}`, { method: 'POST' }));
    toast(paused ? 'Agent repris.' : 'Agent en pause.');
  } catch (error) {
    report(error);
  }
}

/* ── Jeton ─────────────────────────────────────────────────────────────── */

function openCredentials() {
  const dialog = $('#credentials');
  if (dialog.open) return;
  $('#api-key').value = credentials.get();
  dialog.showModal();
}

onUnauthorized(openCredentials);
onCredentialChange((value) => {
  $('#credential-label').textContent = value ? 'Jeton actif' : 'Jeton absent';
  if (value) skills.whoami();
  else $('#whoami-label').hidden = true;
});

/* ── Navigation latérale ─────────────────────────────────────────────── */

const railToggle = $('#rail-toggle');
try {
  const storedRail = localStorage.getItem('kex.agent.rail');
  // Replié d'office sous 1280 px : à 220 px, le rail mangeait la grille des tableaux denses.
  const compactViewport = matchMedia('(min-width: 861px) and (max-width: 1279px)').matches;
  document.documentElement.dataset.rail = storedRail || (compactViewport ? 'collapsed' : 'expanded');
} catch {
  document.documentElement.dataset.rail = 'expanded';
}

function syncRailButton() {
  if (!railToggle) return;
  const collapsed = document.documentElement.dataset.rail === 'collapsed';
  railToggle.setAttribute('aria-pressed', String(collapsed));
  railToggle.setAttribute('aria-label', collapsed ? 'Déplier la navigation' : 'Replier la navigation');
  railToggle.title = collapsed ? 'Déplier la navigation' : 'Replier la navigation';
  const label = railToggle.querySelector('.rail-toggle-label');
  if (label) label.textContent = collapsed ? 'Déplier' : 'Replier';
}

railToggle?.addEventListener('click', () => {
  const next = document.documentElement.dataset.rail === 'collapsed' ? 'expanded' : 'collapsed';
  document.documentElement.dataset.rail = next;
  try { localStorage.setItem('kex.agent.rail', next); } catch { /* préférence locale facultative */ }
  syncRailButton();
});

document.querySelectorAll('.nav-item[aria-label]').forEach((item) => {
  if (!item.title) item.title = item.getAttribute('aria-label');
});

syncRailButton();

/* ── Thème ─────────────────────────────────────────────────────────────── */

const themeToggle = $('#theme-toggle');
const THEME_LABELS = { system: 'Thème : système', light: 'Thème : clair', dark: 'Thème : sombre' };

function readThemeChoice() {
  if (window.argosTheme) {
    const shared = window.argosTheme.get();
    if (shared && shared !== 'system') return shared;
  }
  try {
    const stored = localStorage.getItem('kex.agent.theme');
    if (stored === 'light' || stored === 'dark') return stored;
  } catch {
    /* sans stockage, on suit la préférence du système */
  }
  return 'system';
}

function applyThemeChoice(choice) {
  const mode = choice === 'light' || choice === 'dark' ? choice : 'system';
  if (window.argosTheme) {
    window.argosTheme.set(mode);
  } else if (mode === 'system') {
    delete document.documentElement.dataset.theme;
  } else {
    document.documentElement.dataset.theme = mode;
  }
  try {
    if (mode === 'system') localStorage.removeItem('kex.agent.theme');
    else localStorage.setItem('kex.agent.theme', mode);
  } catch {
    /* le thème reste valable pour la durée de la page */
  }
  syncThemeButton();
}

{
  const initial = readThemeChoice();
  if (initial !== 'system') {
    if (window.argosTheme) window.argosTheme.set(initial);
    else document.documentElement.dataset.theme = initial;
  }
}

function syncThemeButton() {
  const mode = document.documentElement.dataset.theme;
  const normalized = mode === 'light' || mode === 'dark' ? mode : 'system';
  const dark = normalized === 'dark'
    || (normalized === 'system' && matchMedia('(prefers-color-scheme: dark)').matches);
  themeToggle.setAttribute('aria-pressed', String(dark));
  themeToggle.textContent = THEME_LABELS[normalized];
  const preference = $('#preference-theme');
  if (preference) preference.value = normalized;
}

themeToggle.addEventListener('click', () => {
  const next = themeToggle.getAttribute('aria-pressed') === 'true' ? 'light' : 'dark';
  applyThemeChoice(next);
});

/* ── Densité ──────────────────────────────────────────────────────────── */

const densityToggle = $('#density-toggle');
try {
  // index.html porte déjà `compact`, la valeur par défaut : seul un choix contraire change la page.
  if (localStorage.getItem('kex.agent.density') === 'comfortable') delete document.documentElement.dataset.density;
} catch {
  /* sans stockage, l'affichage compact reste la valeur par défaut */
}

function syncDensityButton() {
  const compact = document.documentElement.dataset.density === 'compact';
  densityToggle.setAttribute('aria-pressed', String(compact));
  $('#density-label').textContent = compact ? 'Affichage compact' : 'Affichage confortable';
  const preference = $('#preference-density');
  if (preference) preference.value = compact ? 'compact' : 'comfortable';
}

densityToggle.addEventListener('click', () => {
  const compact = densityToggle.getAttribute('aria-pressed') !== 'true';
  if (compact) document.documentElement.dataset.density = 'compact';
  else delete document.documentElement.dataset.density;
  try {
    localStorage.setItem('kex.agent.density', compact ? 'compact' : 'comfortable');
  } catch {
    /* le choix reste valable pour la durée de la page */
  }
  syncDensityButton();
});

/* ── Préférences d’apparence et d’usage ──────────────────────────────── */

const preference = {
  get(key, fallback) {
    try {
      return localStorage.getItem(`kex.agent.${key}`) ?? fallback;
    } catch {
      return fallback;
    }
  },
  set(key, value) {
    try {
      localStorage.setItem(`kex.agent.${key}`, value);
    } catch {
      /* Le choix reste actif pour la page courante. */
    }
  },
};

// Sous « mouvement réduit » du système, l'actualisation automatique part éteinte : un tableau qui se
// redessine seul est un mouvement que la personne n'a pas demandé. Un choix explicite l'emporte.
const autoRefreshEnabled = () => preference.get('auto-refresh',
  matchMedia('(prefers-reduced-motion: reduce)').matches ? 'false' : 'true') !== 'false';

function syncAutoRefreshButton() {
  const on = autoRefreshEnabled();
  const button = $('#auto-refresh-toggle');
  button.setAttribute('aria-pressed', String(on));
  $('#auto-refresh-label').textContent = on ? 'Auto 15 s' : 'Auto désactivé';
  button.title = on ? 'Actualisation automatique toutes les 15 s — suspendue au survol d’un tableau'
    : 'Actualisation automatique désactivée';
  $('#preference-auto-refresh').checked = on;
}

$('#auto-refresh-toggle').addEventListener('click', () => {
  preference.set('auto-refresh', String(!autoRefreshEnabled()));
  syncAutoRefreshButton();
  $('#announcer').textContent = autoRefreshEnabled() ? 'Actualisation automatique activée' : 'Actualisation automatique désactivée';
});

function applyPreferences() {
  const autoRefresh = autoRefreshEnabled();
  const identifiers = preference.get('identifiers', 'true') === 'true';
  const reducedMotion = preference.get('reduced-motion', 'false') === 'true';
  const dateFormat = preference.get('date-format', 'absolute');
  document.documentElement.dataset.identifiers = identifiers ? 'visible' : 'hidden';
  document.documentElement.dataset.motion = reducedMotion ? 'reduced' : 'full';
  $('#preference-auto-refresh').checked = autoRefresh;
  $('#preference-identifiers').checked = identifiers;
  $('#preference-reduced-motion').checked = reducedMotion;
  $('#preference-date-format').value = dateFormat;
  syncAutoRefreshButton();
  syncThemeButton();
  syncDensityButton();
}

$('#preference-theme').addEventListener('change', (event) => {
  applyThemeChoice(event.target.value);
});

$('#preference-density').addEventListener('change', (event) => {
  const compact = event.target.value === 'compact';
  if (compact) document.documentElement.dataset.density = 'compact';
  else delete document.documentElement.dataset.density;
  preference.set('density', event.target.value);
  syncDensityButton();
});

$('#preference-date-format').addEventListener('change', (event) => {
  preference.set('date-format', event.target.value);
  reload();
});

$('#preference-auto-refresh').addEventListener('change', (event) => {
  preference.set('auto-refresh', String(event.target.checked));
  syncAutoRefreshButton();
});

$('#preference-identifiers').addEventListener('change', (event) => {
  preference.set('identifiers', String(event.target.checked));
  document.documentElement.dataset.identifiers = event.target.checked ? 'visible' : 'hidden';
});

$('#preference-reduced-motion').addEventListener('change', (event) => {
  preference.set('reduced-motion', String(event.target.checked));
  document.documentElement.dataset.motion = event.target.checked ? 'reduced' : 'full';
});

$('#reset-preferences').addEventListener('click', () => {
  for (const key of ['theme', 'density', 'date-format', 'auto-refresh', 'identifiers', 'reduced-motion']) {
    try { localStorage.removeItem(`kex.agent.${key}`); } catch { /* stockage indisponible */ }
  }
  delete document.documentElement.dataset.theme;
  document.documentElement.dataset.density = 'compact';
  syncDensityButton();
  applyPreferences();
  reload();
  toast('Préférences réinitialisées.');
});

/* ── Recherche globale ────────────────────────────────────────────────── */

const commandDialog = $('#command-palette');
const commandQuery = $('#command-query');

const RECENT_COMMANDS_STORAGE = 'kex.agent.command-recent';

function rememberCommand(item) {
  if (!item.href) return;
  const recent = readJson(RECENT_COMMANDS_STORAGE, []).filter((entry) => entry.href !== item.href);
  recent.unshift({ label: item.label, href: item.href, kind: item.kind, keywords: item.keywords || '' });
  writeJson(RECENT_COMMANDS_STORAGE, recent.slice(0, 6));
}

function commandItems() {
  const snapshot = supervision.current();
  const recent = readJson(RECENT_COMMANDS_STORAGE, []).map((item) => ({ ...item, group: 'Récents' }));
  const commands = [
    { label: 'Centre d’opérations', group: 'Navigation', kind: 'Navigation', href: '#/overview', keywords: 'accueil dashboard vue d’ensemble synthèse' },
    { label: 'Prévisions', group: 'Navigation', kind: 'Navigation', href: '#/forecasts', keywords: 'forecast timesfm metriques tendance' },
    { label: 'File de triage', group: 'Navigation', kind: 'Navigation', href: '#/attention', keywords: 'à traiter priorités actions' },
    { label: 'Activité', group: 'Navigation', kind: 'Navigation', href: '#/activity', keywords: 'timeline historique événements' },
    { label: 'Incidents & anomalies', group: 'Navigation', kind: 'Navigation', href: '#/incidents', keywords: 'incident anomalie cockpit' },
    { label: 'Investigations', group: 'Navigation', kind: 'Navigation', href: '#/investigations', keywords: 'hypothèses preuves diagnostic' },
    { label: 'Applications & services', group: 'Navigation', kind: 'Navigation', href: '#/processes', keywords: 'processus supervision services' },
    { label: 'Décisions & approbations', group: 'Navigation', kind: 'Navigation', href: '#/decisions', keywords: 'décisions approbation validation' },
    { label: 'Tâches', group: 'Navigation', kind: 'Navigation', href: '#/tasks', keywords: 'plans durables exécution' },
    { label: 'Conversation', group: 'Navigation', kind: 'Navigation', href: '#/chat', keywords: 'agent chat' },
    { label: 'Agent & MCP', group: 'Navigation', kind: 'Navigation', href: '#/agent', keywords: 'agent autonomie politique charte gouvernance compétences' },
    { label: 'Panneau contextuel', group: 'Actions', kind: 'Action', action: () => $('#open-context-panel').click(), keywords: 'contexte ancrage actions rapides' },
    { label: 'Connaissance', group: 'Navigation', kind: 'Navigation', href: '#/knowledge', keywords: 'mémoire résumés documents rag' },
    { label: 'Système', group: 'Navigation', kind: 'Navigation', href: '#/system', keywords: 'santé health métriques actuator' },
    { label: 'Audit', group: 'Navigation', kind: 'Navigation', href: '#/audit', keywords: 'journal historique traçabilité' },
    { label: 'Connexions MCP', group: 'MCP', kind: 'Intégrations', href: '#/integrations?onglet=mcp', keywords: 'serveur outils externe intégrations' },
    { label: 'Flux & intégrations', group: 'Navigation', kind: 'Navigation', href: '#/integrations', keywords: 'kafka topics lag cluster carte flink sql' },
    { label: 'Supervision AMIS', group: 'Navigation', kind: 'Navigation', href: '#/monitoring', keywords: 'amis prometheus alertmanager sources webhooks promql' },
    { label: 'Alertes & Réconciliation AMIS', group: 'Supervision AMIS', kind: 'AMIS', href: '#/monitoring?onglet=alerts', keywords: 'push pull mismatch silenced inhibited' },
    { label: 'Quarantaine & Replay AMIS', group: 'Supervision AMIS', kind: 'AMIS', href: '#/monitoring?onglet=quarantine', keywords: 'quarantaine structure_hash replay dry_run apply' },
    { label: 'Parseurs DSL & Shadow AMIS', group: 'Supervision AMIS', kind: 'AMIS', href: '#/monitoring?onglet=parsers', keywords: 'dsl re2j shadow quatre yeux parser' },
    { label: 'Agents A2A', group: 'Navigation', kind: 'Intégrations', href: '#/integrations?onglet=a2a', keywords: 'agent pair délégation intégrations' },
    { label: 'Serveur MCP Argos Supervisor', group: 'MCP', kind: 'Configuration', href: '#/settings', keywords: 'sessions catalogue playground' },
    { label: 'Exécuter une analyse maintenant', group: 'Actions', kind: 'Action', action: runCycle, keywords: 'cycle lancer run' },
    { label: 'Nouvelle automatisation', group: 'Actions', kind: 'Action', href: '#/agent', keywords: 'planifier schedule cron' },
    { label: 'Afficher les alertes critiques', group: 'Actions', kind: 'Filtre', href: '#/alerts', keywords: 'erreur critique error' },
    { label: 'Afficher les processus en erreur', group: 'Actions', kind: 'Filtre', href: '#/processes?etat=ERROR', keywords: 'critique panne' },
    { label: 'Réinitialiser le contexte global', group: 'Actions', kind: 'Action', action: () => $('#context-reset')?.click(), keywords: 'filtres environnement processus période' },
    { label: 'Ouvrir les notifications', group: 'Actions', kind: 'Action', action: () => $('#notifications').showModal(), keywords: 'activité alertes' },
    { label: 'Activer le mode présentation', group: 'Actions', kind: 'Action', action: togglePresentation, keywords: 'plein écran' },
    { label: 'Argos Explorer (Kafka & Flink SQL)', group: 'Suite ARGOS', kind: 'EXP', externalHref: 'http://localhost:8080/', keywords: 'argos suite explorer kafka topics sql' },
    { label: 'Argos Architect Studio (Audit & DAT)', group: 'Suite ARGOS', kind: 'ARC', externalHref: 'http://localhost:8765/', keywords: 'argos suite architect dat manifestes' },
    { label: 'Argos RAG (Base documentaire)', group: 'Suite ARGOS', kind: 'RAG', externalHref: 'http://localhost:8088/', keywords: 'argos suite rag connaissances modeles' },
    { label: 'Argos Portal', group: 'Suite ARGOS', kind: 'PTL', externalHref: 'https://devdownin.github.io/Argos/', keywords: 'argos suite portail documentation' },
  ];
  for (const process of snapshot?.processes || []) {
    commands.push({ label: process.name, group: 'Processus', kind: `Processus · ${process.state}`,
      href: `#/processes?processus=${encodeURIComponent(process.processId)}`,
      keywords: [process.processId, process.environment, process.env, process.stage].filter(Boolean).join(' ') });
  }
  for (const alert of snapshot?.alerts || []) {
    commands.push({ label: alert.title, group: 'Alertes', kind: `Alerte · ${alert.processName}`,
      href: `#/alerts?alerte=${encodeURIComponent(alert.id)}`,
      keywords: `${alert.severity || ''} ${alert.processName || ''}` });
  }
  for (const decision of snapshot?.pending || []) {
    commands.push({ label: decision.action, group: 'Décisions', kind: `Décision · ${decision.processName}`,
      href: `#/decisions?decision=${encodeURIComponent(decision.id)}`,
      keywords: `${decision.objective || ''} ${decision.processName || ''}` });
  }
  for (const shortcut of supervision.processShortcuts()) {
    commands.push({
      label: shortcut.label,
      group: shortcut.type === 'view' ? 'Vues sauvegardées' : 'Favoris',
      kind: shortcut.type === 'view' ? 'Vue processus' : 'Processus favori',
      href: shortcut.href,
      keywords: shortcut.keywords,
    });
  }
  const seen = new Set();
  return [...recent, ...commands].filter((item) => {
    const key = item.href ? `href:${item.href}` : item.externalHref ? `ext:${item.externalHref}` : `action:${item.label}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

function selectCommand(buttons, index) {
  buttons.forEach((button, i) => {
    const active = i === index;
    button.classList.toggle('selected', active);
    button.setAttribute('aria-selected', String(active));
  });
  if (buttons[index]) commandQuery.setAttribute('aria-activedescendant', buttons[index].id);
  else commandQuery.removeAttribute('aria-activedescendant');
}

// Le relevé Kafka ne part qu'à la deuxième lettre : ouvrir la palette pour changer d'écran ne doit rien
// demander au broker. Au-delà de huit réponses, on invite à préciser plutôt que de noyer les commandes.
const KAFKA_QUERY_MIN = 2;
const KAFKA_MATCHES = 8;
let kafkaNames = null;
let kafkaReading = null;

function kafkaCommands(query) {
  if (query.length < KAFKA_QUERY_MIN) return { items: [], status: '' };
  if (!kafkaNames) return { items: [], status: 'Recherche dans les topics et les groupes…' };
  const { topics, groups, problem, read, candidates } = kafkaNames;
  if (problem) return { items: [], status: `Topics et groupes non relevés : ${problem}` };
  const foundTopics = topics.filter((topic) => topic.name.toLowerCase().includes(query));
  const foundGroups = groups.filter((row) => row.group.toLowerCase().includes(query));
  const items = [
    ...foundTopics.slice(0, KAFKA_MATCHES).map((topic) => ({ label: topic.name, group: 'Topics Kafka',
      kind: topic.deadLetter ? 'Topic de rebut' : 'Topic', href: kafka.topicHref(topic.name) })),
    ...foundGroups.slice(0, KAFKA_MATCHES).map((row) => ({ label: row.group, group: 'Groupes consommateurs',
      kind: `Groupe · ${row.topic}`, href: kafka.topicHref(row.topic, row.group) })),
  ];
  const hidden = foundTopics.length + foundGroups.length - items.length;
  return { items, status: [
    hidden > 0 && `${hidden} autre(s) topic(s) ou groupe(s) : précisez la recherche.`,
    read < candidates && `Groupes relevés sur ${read} topic(s) sur ${candidates}.`,
  ].filter(Boolean).join(' ') };
}

function readKafkaNames() {
  const reading = kafka.knownNames();
  if (reading === kafkaReading) return;
  kafkaReading = reading;
  reading.then((names) => {
    if (reading !== kafkaReading) return;
    kafkaNames = names;
    if (commandDialog.open) renderCommands({ keepSelection: true });
  });
}

function renderCommands({ keepSelection = false } = {}) {
  const query = commandQuery.value.trim().toLowerCase();
  const results = $('#command-results');
  const chosen = keepSelection && results.querySelector('.selected')?.dataset.key;
  const fromKafka = kafkaCommands(query);
  const matches = commandItems().filter((item) => !query
    || `${item.label} ${item.kind} ${item.group} ${item.keywords || ''}`.toLowerCase().includes(query)).slice(0, 18);
  const known = new Set(matches.map((item) => item.href).filter(Boolean));
  matches.push(...fromKafka.items.filter((item) => !known.has(item.href)));
  $('#command-status').textContent = fromKafka.status;
  if (query.length >= KAFKA_QUERY_MIN) readKafkaNames();
  if (!matches.length) {
    results.replaceChildren(el('p', 'command-empty', 'Aucun résultat.'));
    commandQuery.removeAttribute('aria-activedescendant');
    return;
  }
  const nodes = [];
  let group = null;
  matches.forEach((item, index) => {
    if (item.group !== group) {
      group = item.group;
      nodes.push(el('div', 'command-group', group));
    }
    const button = el('button', 'command-result');
    button.type = 'button';
    button.id = `command-option-${index}`;
    button.setAttribute('role', 'option');
    button.setAttribute('aria-selected', 'false');
    button.dataset.index = String(index);
    button.dataset.key = item.href || item.externalHref || item.label;
    button.append(el('span', 'strong', item.label), el('span', 'hint', item.kind));
    button.addEventListener('click', () => {
      commandDialog.close();
      rememberCommand(item);
      if (item.externalHref) window.open(item.externalHref, '_blank', 'noopener,noreferrer');
      else if (item.href) location.hash = item.href;
      else item.action?.();
    });
    nodes.push(button);
  });
  results.replaceChildren(...nodes);
  // Le relevé Kafka arrive pendant qu'on navigue au clavier : il ne déplace pas la ligne choisie.
  const buttons = [...results.querySelectorAll('button')];
  selectCommand(buttons, Math.max(0, buttons.findIndex((button) => button.dataset.key === chosen)));
}

function openCommand() {
  renderCommands();
  commandDialog.showModal();
  commandQuery.focus();
}

$('#open-command').addEventListener('click', openCommand);
commandQuery.addEventListener('input', () => renderCommands());
commandQuery.addEventListener('keydown', (event) => {
  if (event.key === 'Escape') {
    event.preventDefault();
    commandDialog.close();
    return;
  }
  const buttons = [...$('#command-results').querySelectorAll('button')];
  if (!buttons.length) return;
  const current = Math.max(0, buttons.findIndex((button) => button.classList.contains('selected')));
  if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    event.preventDefault();
    const next = (current + (event.key === 'ArrowDown' ? 1 : -1) + buttons.length) % buttons.length;
    selectCommand(buttons, next);
    buttons[next].scrollIntoView({ block: 'nearest' });
  } else if (event.key === 'Enter') {
    event.preventDefault();
    buttons[current].click();
  }
});
addEventListener('keydown', (event) => {
  const editing = /^(INPUT|TEXTAREA|SELECT)$/.test(document.activeElement?.tagName);
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault();
    if (!commandDialog.open) openCommand();
  } else if (event.key === '/' && !editing && !commandDialog.open) {
    event.preventDefault();
    openCommand();
  }
});

const notificationsDialog = $('#notifications');
$('#open-notifications').addEventListener('click', () => notificationsDialog.showModal());
$('#close-notifications').addEventListener('click', () => notificationsDialog.close());
$('#mark-notifications-read').addEventListener('click', () => {
  writeJson('kex.agent.notifications.read', notificationItems.map((item) => item.id));
  renderNotifications(supervision.current());
});

function togglePresentation() {
  const enabled = document.documentElement.dataset.presentation !== 'true';
  document.documentElement.dataset.presentation = String(enabled);
  $('#presentation-toggle').setAttribute('aria-pressed', String(enabled));
  $('#presentation-toggle').textContent = enabled ? 'Quitter la présentation' : 'Mode présentation';
  toast(enabled ? 'Mode présentation activé.' : 'Mode présentation désactivé.');
}

$('#presentation-toggle').addEventListener('click', togglePresentation);

function showActionFeedback(detail) {
  const host = $('#action-feedback');
  if (!detail?.message) return;
  host.replaceChildren(el('strong', null, 'Dernière action · '), document.createTextNode(detail.message),
    el('span', 'muted', ` ${ago(detail.at) || ''}`));
  host.hidden = false;
}
addEventListener('kex:run-cycle', runCycle);
addEventListener('kex:action', (event) => {
  showActionFeedback(event.detail);
  renderNotifications(supervision.current());
});
showActionFeedback(readJson('kex.agent.last-action', null));

/* ── Rafraîchissement ──────────────────────────────────────────────────── */

// Sans lui, un onglet laissé ouvert affiche des données de dix minutes sous un libellé qui dit
// « il y a 4 secondes » : l'écran ment précisément sur ce que tout le reste s'attache à dire.
const REFRESH_MS = 15_000;
const TICK_MS = 1_000;

// Les écrans qui portent un formulaire ne se rafraîchissent pas : un rendu par-dessus effacerait
// ce que quelqu'un est en train de saisir. Le chat non plus, pour la même raison.
const SELF_REFRESHING = new Set([
  'overview', 'attention', 'processes', 'decisions', 'alerts', 'incidents', 'audit',
  'integrations', 'knowledge', 'system',
]);

/**
 * Un sondage est suspendu quand l'onglet est caché — il n'y a personne pour lire et chaque cycle
 * coûte au budget de l'agent — et quand un panneau ou un dialogue est ouvert : re-rendre sous
 * quelqu'un qui lit une décision avant de l'approuver est hostile.
 */
function paused() {
  // L'assistant contextuel n'en fait pas partie : il est non modal, à côté d'une vue qu'on continue
  // de lire — la figer pendant l'échange ferait raisonner sur un état passé.
  return document.hidden || drawerOpen()
    || document.querySelector('dialog[open]') !== null
    // Une ligne ne se déplace pas sous le pointeur ni sous le focus clavier de qui la lit.
    || document.querySelector('main table:hover, main table:focus-within') !== null
    // Une carte des flux redessinée sous le pointeur perdrait le rayon d'impact qu'on y lit.
    || document.querySelector('main .flow-map:hover, main .flow-map:focus-within') !== null;
}

async function backgroundRefresh() {
  if (paused() || !autoRefreshEnabled()) return;
  await refreshStatus(true);
  const view = currentView();
  if (SELF_REFRESHING.has(view)) await VIEWS[view].load?.();
}

// Le libellé de fraîcheur vieillit tout seul, sans requête : c'est lui qui doit dire la vérité
// entre deux sondages.
function tick() {
  if (document.hidden) return;
  if (status) renderStatus(status);
  document.querySelectorAll('.age[data-age]').forEach(refreshAge);
  document.querySelectorAll('.data-freshness[data-at]').forEach((node) => refreshFreshnessTag(node));
}

// Barre basse mobile : « Plus » ouvre les sections hors pilotage, une navigation la referme.
$('#nav-more').addEventListener('click', () => {
  const expanded = $('#rail-nav').classList.toggle('expanded');
  $('#nav-more').setAttribute('aria-expanded', String(expanded));
});
addEventListener('hashchange', () => {
  $('#rail-nav').classList.remove('expanded');
  $('#nav-more').setAttribute('aria-expanded', 'false');
});

setInterval(backgroundRefresh, REFRESH_MS);
setInterval(tick, TICK_MS);
// Un onglet qu'on retrouve doit être à jour tout de suite, pas au prochain sondage.
addEventListener('visibilitychange', () => {
  if (!document.hidden) backgroundRefresh();
});

/* ── Connectivité ──────────────────────────────────────────────────────── */

// `navigator.onLine` ne prouve pas qu'on atteint l'agent — un réseau sans route vers lui se dit
// « en ligne ». Il prouve en revanche l'inverse : hors ligne, plus rien n'est à jour, et l'écran
// continuerait de se lire comme d'habitude. L'échec de sondage reste porté par la pastille d'état.
function syncConnectivity() {
  $('#offline').hidden = navigator.onLine;
}

addEventListener('online', () => {
  syncConnectivity();
  backgroundRefresh();
});
addEventListener('offline', syncConnectivity);

/* ── Panneau contextuel ────────────────────────────────────────────────── */

const PERIOD_NAMES = { '15m': '15 min', '1h': '1 h', '6h': '6 h', '24h': '24 h', '7d': '7 j', all: 'toute la période' };

function contextAnchor(view) {
  const parts = [VIEWS[view].title];
  if (!VIEWS[view].scoped) return [...parts, 'sans filtre de contexte'].join(' · ');
  const context = operatorContext();
  const process = context.process
    ? (supervision.current()?.processes || []).find((item) => item.processId === context.process)?.name || context.process
    : 'tous les processus';
  return [...parts, process, PERIOD_NAMES[context.period] || context.period].join(' · ');
}

/** Gestes de lecture (N0) ou de navigation : rien ici ne modifie un système. */
function contextActions(view) {
  const link = (label, href) => {
    const anchor = el('a', 'ghost', label);
    anchor.href = href;
    return anchor;
  };
  const button = (label, handler) => {
    const node = el('button', 'ghost', label);
    node.type = 'button';
    node.addEventListener('click', handler);
    return node;
  };
  const actions = [
    button('Interroger l’agent sur ce contexte', () => {
      closeContextPanel();
      dispatchEvent(new CustomEvent('kex:context-chat', { detail: {
        title: 'Interroger l’agent', context: `Contexte de la console : ${contextAnchor(view)}.`,
        contextId: `context-panel:${contextAnchor(view)}`,
      } }));
    }),
    button('Actualiser la vue', () => reload()),
  ];
  if (view === 'overview') actions.push(link('Voir tout ce qui est à traiter', '#/attention'), link('Investigations', '#/investigations'));
  if (view !== 'chat') actions.push(link('Ouvrir la conversation', '#/chat'));
  return actions;
}

function renderContextPanel(view = currentView()) {
  if ($('#context-panel').hidden) return;
  $('#context-panel-title').textContent = VIEWS[view].title;
  $('#context-panel-anchor').textContent = contextAnchor(view);
  $('#context-panel-actions').replaceChildren(...contextActions(view).map((action) => {
    const item = el('li');
    item.append(action);
    return item;
  }));
}

function openContextPanel({ focus = true } = {}) {
  $('#context-panel').hidden = false;
  document.documentElement.dataset.contextPanel = 'open';
  $('#open-context-panel').setAttribute('aria-expanded', 'true');
  try { localStorage.setItem('kex.agent.context-panel', 'open'); } catch { /* préférence locale */ }
  renderContextPanel();
  if (focus) $('#context-panel-close').focus();
}

function closeContextPanel() {
  const hadFocus = $('#context-panel').contains(document.activeElement);
  $('#context-panel').hidden = true;
  delete document.documentElement.dataset.contextPanel;
  $('#open-context-panel').setAttribute('aria-expanded', 'false');
  try { localStorage.removeItem('kex.agent.context-panel'); } catch { /* préférence locale */ }
  if (hadFocus) $('#open-context-panel').focus();
}

// Le panneau se cale sous la barre du haut, dont la hauteur dépend de la largeur et du contenu.
new ResizeObserver(() => {
  const bottom = Math.round($('.topbar').getBoundingClientRect().bottom);
  document.documentElement.style.setProperty('--topbar-bottom', `${bottom}px`);
}).observe($('.topbar'));

$('#open-context-panel').addEventListener('click', () =>
  ($('#context-panel').hidden ? openContextPanel() : closeContextPanel()));
$('#context-panel-close').addEventListener('click', closeContextPanel);
$('#context-panel').addEventListener('keydown', (event) => {
  if (event.key === 'Escape') closeContextPanel();
});
// Le panneau suit le contexte : un changement de processus ou de période se relit dans l'ancrage.
addEventListener('kex:operator-context', () => renderContextPanel());

/* ── Routage ───────────────────────────────────────────────────────────── */

const currentView = () => (VIEWS[viewName()] ? viewName() : 'overview');

let rendered = null;

async function route() {
  const view = currentView();
  forecasts.setActive(view === 'forecasts');
  if (VIEWS[view].scoped && applyContextFromUrl()) {
    rendered = null;
    syncOperatorContext(supervision.current());
    const context = operatorContext();
    showContextProcess(context.process);
    $('#context-period').value = context.period || DEFAULT_PERIOD;
  }
  // Un changement de paramètre — filtre, panneau ouvert — n'est pas un changement de vue : le
  // recharger referait une requête et écraserait ce que l'utilisateur vient d'ouvrir.
  if (view !== rendered) {
    abortViewRequests();
    rendered = view;
    const navKey = VIEWS[view].nav || view;
    for (const key of Object.keys(VIEWS)) {
      $(`#view-${key}`).hidden = key !== view;
      // Une vue absorbée par une autre (alias) n'a plus d'entrée propre dans la navigation.
      const link = document.querySelector(`.nav-item[data-view="${key}"]`);
      if (!link) continue;
      if (key === navKey) link.setAttribute('aria-current', 'page');
      else link.removeAttribute('aria-current');
    }
    // Sur mobile la navigation défile horizontalement : l'entrée courante doit être visible, sinon
    // rien ne dit où l'on est après un lien profond (#/integrations depuis la mise en route).
    // `start`, pas `nearest` : la barre s'aimante sur le début de ses entrées, et `nearest` laissait
    // l'aimantation recaler sur la voisine, l'entrée courante coupée au bord droit.
    document.querySelector('.nav-item[aria-current="page"]')?.scrollIntoView({ block: 'nearest', inline: 'start' });
    placeOperatorContext(view);
    writeContextToUrl();
    renderContextPanel(view);
    $('#crumb').textContent = VIEWS[view].title;
    // Le titre suit la vue : un onglet parmi dix ne se retrouve pas, et un signet pris sur un
    // écran précis reviendrait avec le nom de l'application pour seul repère.
    document.title = `${VIEWS[view].title} — Argos Supervisor Control Center`;
    $('#announcer').textContent = VIEWS[view].title;
    // `main` garde son défilement d'un écran à l'autre — ce n'est qu'un attribut `hidden` qui
    // change, pas un nouveau document. Sans ça, quitter un long tableau de processus scrollé
    // en bas ouvre l'écran suivant déjà scrollé, avec son en-tête hors champ.
    $('#main').scrollTop = 0;
    supervision.syncFilters();
    tools.syncFilters();
    await VIEWS[view].load?.();
  }
  else {
    supervision.syncFilters();
    tools.syncFilters();
  }
  await restoreDrawerFromUrl();
}

/**
 * Recharge l'écran courant, que {@link route} laisserait intact faute de changement de vue. Sans
 * cela, l'écran affiché pendant la saisie du jeton reste sur son « Jeton refusé » : le sondage de
 * fond rattrape les vues qui s'auto-rafraîchissent, jamais Configuration ni Agent, qui portent un
 * formulaire et en sont exclues.
 */
function reload() {
  rendered = null;
  return route();
}

/* ── Démarrage ─────────────────────────────────────────────────────────── */

supervision.wire();
supervision.onSnapshot(renderBadges);
tools.wire();
a2a.wire();
forecasts.wire();
llm.wire();
skills.wire();
automations.wire();
investigations.wire();
tasks.wire();
proposals.wire();
$('#refresh-tasks')?.addEventListener('click', () => { a2a.delegations().catch(() => {}); });
chat.wire(openCredentials);
wireOperatorContext();

$('#refresh-activity')?.addEventListener('click', supervision.activity);
$('#run-cycle').addEventListener('click', runCycle);
$('#toggle-pause').addEventListener('click', togglePause);
$('#open-credentials').addEventListener('click', openCredentials);
const actionMenu = document.querySelector('.action-menu');
actionMenu.addEventListener('click', (event) => {
  if (event.target.closest('.menu-action')) actionMenu.removeAttribute('open');
});
document.addEventListener('pointerdown', (event) => {
  if (actionMenu.open && !actionMenu.contains(event.target)) actionMenu.removeAttribute('open');
});
document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape' && actionMenu.open) {
    event.preventDefault();
    actionMenu.removeAttribute('open');
    actionMenu.querySelector('summary')?.focus();
  }
});

// Adapte le repère visuel du raccourci clavier à la plateforme (⌘K sur Apple, Ctrl K ailleurs).
const shortcutBadge = $('#command-shortcut');
if (shortcutBadge && !/Mac|iPhone|iPad|iPod/i.test(navigator.userAgentData?.platform || navigator.platform || '')) {
  shortcutBadge.textContent = 'Ctrl K';
}

$('#credentials-form').addEventListener('submit', (event) => {
  if (event.submitter?.value === 'cancel') return;
  credentials.set($('#api-key').value.trim());
  toast(credentials.get() ? 'Jeton enregistré.' : 'Jeton effacé.');
  refreshStatus();
  reload();
});

$('#forget-key').addEventListener('click', () => {
  credentials.set('');
  $('#credentials').close();
});

mcpServer.bind();
addEventListener('hashchange', route);
// La barre du haut se rapproche dès que le contenu défile sous elle. Un attribut plutôt qu'un
// style posé ici : le rendu reste dans la feuille de style, et l'écoute est passive.
$('#main').addEventListener('scroll', (event) => {
  const scrolled = String(event.currentTarget.scrollTop > 4);
  if (document.documentElement.dataset.scrolled !== scrolled) document.documentElement.dataset.scrolled = scrolled;
}, { passive: true });

syncThemeButton();
syncDensityButton();
applyPreferences();
syncConnectivity();
$('#credential-label').textContent = credentials.get() ? 'Jeton actif' : 'Jeton absent';
// Une ligne directe, pas onCredentialChange : ce jeton vient de sessionStorage, il ne passe
// jamais par credentials.set() ici, donc l'écouteur ne se déclencherait pas de lui-même.
if (credentials.get()) skills.whoami();
// Rouvert au rechargement sans prendre le focus : la personne n'a rien demandé à cet instant.
try {
  if (localStorage.getItem('kex.agent.context-panel') === 'open') openContextPanel({ focus: false });
} catch { /* préférence locale facultative */ }
route();
refreshStatus();
if (!credentials.get()) openCredentials();
