// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Les vues de supervision : observer → comprendre → décider → agir → vérifier.

import { CAPABILITIES, changeKindLabel, coverageSentence, stopReasonLabel } from './vocabulary.js';
import { timeline as correlatedTimeline } from './timeline.js';
import { declaredOwners, deploymentLane } from './incident-sources.js';
import * as topology from './topology.js';
import {
  $, ageText, ago, api, busy, circuitBreakersValue, clockTime, confirmAction, cycleAction, definition, dismissDrawer,
  downloadCsv, drawerOpen, duration, el, empty, errorState, frag, freshnessTag, inOperatorPeriod, loading,
  openDrawer, operatorContext, params, percent, registerDrawer, render, report, setOperatorContext, setParams, skeleton, sortable, sparkline, stamp, stateMark,
  riskTag, stateTag, toast,
} from './core.js';
import * as forecasts from './forecasts.js';
import { processForecasts } from './process-forecasts.js';
import { RISK_LEVELS, riskLabel } from './risk-scale.js';
import { businessFacts, criticalityRank } from './business.js';
import { auditLane, activityLanes, decisionFlow } from './agent-figures.js';
import { activityFrieze, decisionSankey } from './agent-graphics.js';
import { cycleBars, stateShare, stateStrip, stripLegend } from './cycle-graphics.js';
import { processCells } from './cycle-series.js';
import { followUpContext, followUpLine, followUpPanel, historyList, isOpen, loadIdentity, statusTag, takeButton } from './alert-follow-up.js';
import { linkNames } from './kafka-links.js';
import { heroCycle, heroSummary, lastCycleFailed } from './overview-summary.js';

const BASE = '/api/agent/supervision';
const PROCESS_FILTER_STORAGE = 'kex.agent.filters.processes';
const DECISION_FILTER_STORAGE = 'kex.agent.filters.decisions';
const FAVORITES_STORAGE = 'kex.agent.favorite-processes';
const SAVED_VIEWS_STORAGE = 'kex.agent.saved-process-views';

function stored(key, fallback) {
  try {
    return JSON.parse(localStorage.getItem(key)) || fallback;
  } catch {
    return fallback;
  }
}

function remember(key, value) {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    /* Le filtrage reste utilisable sans stockage persistant. */
  }
}

const MODES = {
  AUTOMATIC: 'Automatique',
  SUPERVISED: 'Supervisé',
  MANUAL: 'Manuel',
};

const AUTONOMY = {
  AUTOMATIC: 'Automatique',
  SUPERVISED: 'Validation humaine',
  FORBIDDEN: 'Interdit',
};

const DECISION_LABELS = {
  PENDING_APPROVAL: 'Validation requise',
  EXECUTED: 'Exécutée (historique)',
  EXECUTED_UNVERIFIED: 'Exécutée — objectif non vérifié',
  VERIFIED: 'Résultat confirmé',
  VERIFICATION_FAILED: 'Exécutée — objectif non atteint',
  VERIFICATION_UNKNOWN: 'Exécutée — résultat indéterminé',
  REJECTED: 'Refusée',
  FAILED: 'Échec',
  EXPIRED: 'Expirée sans réponse',
  BLOCKED: 'Recommandation seule',
  SIMULATED: 'Simulée (aucun outil lié)',
};

const DECISION_STATES = {
  PENDING_APPROVAL: 'PENDING',
  EXECUTED: 'UNKNOWN',
  EXECUTED_UNVERIFIED: 'UNKNOWN',
  VERIFIED: 'OK',
  VERIFICATION_FAILED: 'ERROR',
  VERIFICATION_UNKNOWN: 'WARNING',
  REJECTED: 'UNKNOWN',
  FAILED: 'ERROR',
  EXPIRED: 'WARNING',
  BLOCKED: 'WARNING',
  SIMULATED: 'WARNING',
};

const AGENT_STATES = {
  OPERATIONAL: { tag: 'OK', label: 'OPÉRATIONNEL', mark: '●' },
  // Distinct d'OPÉRATIONNEL et distinct de DÉGRADÉ : rien n'a été mesuré, ce qui n'affirme ni
  // que tout va bien, ni que quelque chose va mal.
  UNKNOWN: { tag: 'UNKNOWN', label: 'EN ATTENTE D’ANALYSE', mark: '?' },
  DEGRADED: { tag: 'WARNING', label: 'DÉGRADÉ', mark: '▲' },
  ERROR: { tag: 'ERROR', label: 'EN ERREUR', mark: '✕' },
  PAUSED: { tag: 'PAUSED', label: 'EN PAUSE', mark: '⏸' },
  ANALYSING: { tag: 'RUNNING', label: 'ANALYSE EN COURS', mark: '◌' },
};

/** Un seul dictionnaire d'états : l'en-tête et la fiche Agent ne peuvent pas diverger. */
export const agentState = (state) =>
  AGENT_STATES[state] || { tag: 'UNKNOWN', label: 'EN ATTENTE D’ANALYSE', mark: '?' };

// Cache du dernier overview : plusieurs vues en dépendent, et deux requêtes concurrentes
// afficheraient des compteurs qui se contredisent d'un panneau à l'autre.
let snapshot = null;
let previousCycle = null;
let comparedCycle = null;
let animateCycleChanges = false;
const watchers = new Set();

export const onSnapshot = (watcher) => watchers.add(watcher);

// Niveau N0–N3 déclaré par capacité. Lu une fois : il vient de la configuration, qui ne change qu'au
// redémarrage. Un échec laisse {@code null} — « non lu », distinct de « non déclaré » — et sera retenté.
let risks = null;

async function loadRisks() {
  if (risks) return;
  risks = await api(`${BASE}/risks`).catch(() => null);
}

export async function refresh() {
  // L'historique éclaire l'instantané, il ne le conditionne pas : illisible, ses dessins manquent, rien d'autre.
  const [next, series] = await Promise.all([api(`${BASE}/overview`), api(`${BASE}/history`).catch(() => null), loadRisks(), loadIdentity()]);
  history = series?.cycles?.length ? series : null;
  const cycle = next.agent?.lastCycleId || next.agent?.lastCycleAt;
  const oldCycle = snapshot?.agent?.lastCycleId || snapshot?.agent?.lastCycleAt;
  animateCycleChanges = Boolean(cycle && oldCycle && cycle !== oldCycle);
  if (animateCycleChanges) {
    previousCycle = snapshot;
    comparedCycle = cycle;
  }
  snapshot = next;
  watchers.forEach((watcher) => watcher(snapshot));
  return snapshot;
}

let history = null;

export const current = () => snapshot;

/** Contexte métier déclaré d'un processus, absent quand rien n'est déclaré. */
const businessOf = (processId) => (snapshot?.business || []).find((item) => item.processId === processId);

/** Criticité, échéance et impact déclarés, sur une ligne ; rien quand rien n'est déclaré. */
function businessLine(processId) {
  const facts = businessFacts(businessOf(processId));
  if (!facts.length) return null;
  const line = el('div', 'business-line');
  facts.forEach((fact) => {
    const item = el('span', `business-fact business-${fact.kind}`, fact.text);
    if (fact.tone) item.dataset.tone = fact.tone;
    line.append(item);
  });
  return line;
}

function matchesOperatorProcess(item, context) {
  if (!context.process) return true;
  return item.processId === context.process || item.id === context.process;
}

function operatorTimestamp(item) {
  return item.lastRun || item.lastSeenAt || item.firstSeenAt || item.decidedAt || item.resolvedAt
    || item.createdAt || item.at || item.expiresAt;
}

function contextual(data) {
  const context = operatorContext();
  const processes = (data.processes || []).filter((item) =>
    matchesOperatorProcess(item, context) && inOperatorPeriod(item.lastRun, context));
  const alerts = (data.alerts || []).filter((item) =>
    matchesOperatorProcess(item, context) && inOperatorPeriod(operatorTimestamp(item), context));
  const pending = (data.pending || []).filter((item) =>
    matchesOperatorProcess(item, context) && inOperatorPeriod(operatorTimestamp(item), context));
  if (!context.process && context.period === 'all') return data;
  return {
    ...data, processes, alerts, pending,
    processesMonitored: processes.length,
    processesOk: processes.filter((item) => item.state === 'OK').length,
    processesWarning: processes.filter((item) => item.state === 'WARNING').length,
    processesError: processes.filter((item) => item.state === 'ERROR').length,
    processesUnknown: processes.filter((item) => item.state === 'UNKNOWN').length,
    anomaliesDetected: alerts.length,
    pendingApprovals: pending.length,
  };
}

/* ── Vue d'ensemble ────────────────────────────────────────────────────── */

export async function overview() {
  // Les risques restent une lecture indépendante de l'état des processus.
  forecasts.dashboard();
  const host = $('#kpis');
  if (!host.querySelector('.kpis-grid')) host.replaceChildren(skeleton('kpis', 'Analyse des processus…'));
  try {
    const data = contextual(await refresh());
    renderOverviewHero(data);
    $('#agent-brief').replaceChildren(agentBrief(data));
    host.replaceChildren(kpis(data, cycleBaseline(data)));
    $('#incident-banner').replaceChildren(...incidentBanners(data.incidents));
    $('#overview-processes').replaceChildren(processTable(prioritized(data.processes), openProcess, 8, COMPACT));
    $('#overview-attention').replaceChildren(attention(data));
    // Un panneau qui attend une décision n'a pas à ressembler à un panneau qui n'a rien à signaler.
    const pendingCount = (data.pending || []).length;
    const attentionPanel = $('#overview-attention').closest('.panel');
    if (pendingCount) attentionPanel.dataset.state = 'PENDING';
    else delete attentionPanel.dataset.state;
    $('#overview-timeline').replaceChildren(timeline(data.lastCycle));
  } catch (error) {
    host.replaceChildren(errorState(error, overview));
    $('#overview-processes').replaceChildren();
    $('#overview-attention').replaceChildren();
    $('#overview-timeline').replaceChildren();
  }
}

function agentBrief(data) {
  const wrap = el('div', 'agent-brief');
  const alert = data.alerts?.[0];
  const pending = data.pending?.length || 0;
  if (!alert) {
    // Sans cycle, ou après un cycle en échec, rien n'a été cherché : « aucune anomalie » serait une
    // absence affirmée sans relevé. Le constat n'est dit que sur un cycle qui a abouti.
    if (data.processesMonitored && (!data.agent?.lastCycleAt || lastCycleFailed(data))) {
      wrap.append(el('p', 'brief-lead', data.agent?.lastCycleAt
        ? 'Le dernier cycle a échoué : l’état des processus n’a pas été relevé.'
        : 'Aucun cycle exécuté : aucune anomalie n’a encore été recherchée.'));
      wrap.append(el('p', 'hint', pending ? `${pending} décision(s) reste(nt) néanmoins à traiter.`
        : 'Lancez une analyse pour obtenir un premier constat.'));
      return wrap;
    }
    const message = data.processesMonitored
      ? `Le dernier cycle n’a relevé aucune anomalie active sur les ${data.processesMonitored} processus surveillés.`
      : 'Aucun processus n’est encore configuré : l’agent ne peut pas établir de diagnostic.';
    wrap.append(el('p', 'brief-lead', message));
    wrap.append(el('p', 'hint', pending ? `${pending} décision(s) reste(nt) néanmoins à traiter.`
      : 'Aucune intervention humaine n’est requise.'));
    return wrap;
  }
  const severity = alert.severity === 'ERROR' ? 'critique' : 'à surveiller';
  wrap.append(el('p', 'brief-lead',
    // L'analyse du modèle finit souvent sa phrase : on ne pose le point que s'il manque.
    `${alert.processName} est ${severity} : ${(alert.analysis || alert.title).replace(/[.\s]+$/, '')}.`));
  if (alert.probableCause) wrap.append(el('p', null, `Cause probable : ${alert.probableCause}`));
  if (alert.recommendation) wrap.append(el('p', 'hint', `Recommandation : ${alert.recommendation}`));
  const actions = el('div', 'brief-actions');
  const inspect = el('button', 'ghost', 'Examiner');
  inspect.type = 'button';
  inspect.setAttribute('aria-label', `Examiner : ${alert.title}`);
  inspect.addEventListener('click', () => openAnomaly(alert));
  actions.append(inspect);
  if (alert.pendingDecisionId) {
    const decide = el('button', 'primary', 'Ouvrir la décision');
    decide.type = 'button';
    decide.addEventListener('click', () => openDecision(alert.pendingDecisionId));
    actions.append(decide);
  }
  wrap.append(actions);
  return wrap;
}

export function liveCycle(progress) {
  const host = $('#cycle-live');
  const hero = $('#overview-cycle');
  if (!progress) {
    host.hidden = true;
    host.replaceChildren();
    hero.classList.remove('is-running');
    if (snapshot) renderHeroCycle(snapshot);
    else $('#overview-cycle-label').textContent = 'En attente du premier cycle';
    return;
  }
  hero.classList.add('is-running');
  $('#overview-cycle-label').textContent = `Analyse en cours · ${progress.events?.length || 0} étape(s) atteinte(s)`;
  host.hidden = false;
  const heading = el('div', 'cycle-live-head');
  heading.append(el('span', 'live-pulse'));
  heading.append(el('strong', null, 'Analyse en cours'));
  heading.append(el('span', 'muted', `${progress.events?.length || 0} étape(s) atteinte(s)`));
  host.replaceChildren(heading, timeline(progress));
}

/* ── File d'action ─────────────────────────────────────────────────────── */

export async function attentionView() {
  await render($('#attention-workspace'), async () => contextual(await refresh()), (data) => {
    const severity = { ERROR: 0, WARNING: 1, UNKNOWN: 2, OK: 3 };
    const pending = [...(data.pending || [])].sort((a, b) => {
      const left = a.expiresAt ? new Date(a.expiresAt).getTime() : Number.MAX_SAFE_INTEGER;
      const right = b.expiresAt ? new Date(b.expiresAt).getTime() : Number.MAX_SAFE_INTEGER;
      return left - right || (b.confidence || 0) - (a.confidence || 0);
    });
    const alerts = [...(data.alerts || [])].sort((a, b) =>
      (severity[a.severity] ?? 9) - (severity[b.severity] ?? 9)
      || new Date(a.firstSeenAt || a.lastSeenAt || 0) - new Date(b.firstSeenAt || b.lastSeenAt || 0));
    const degraded = (data.processes || [])
      .filter((process) => ['WARNING', 'ERROR', 'UNKNOWN'].includes(process.state))
      .sort((a, b) => (severity[a.state] ?? 9) - (severity[b.state] ?? 9)
        || new Date(a.lastRun || 0) - new Date(b.lastRun || 0));

    const total = pending.length + alerts.length + degraded.length;
    const critical = alerts.filter((item) => item.severity === 'ERROR').length
      + degraded.filter((item) => item.state === 'ERROR').length;
    const workspace = el('div', 'attention-grid');
    if (!data.processesMonitored && !(current()?.processes?.length)) {
      // Sur une file vide, « Actualiser » ne ramène rien : le geste qui compte est celui-ci.
      const guide = empty('Aucun processus sous surveillance.',
        'Déclarez votre premier processus pour remplir cette file avec des observations réelles.',
        { href: '#/chat?creation=process', label: 'Préparer un processus' });
      guide.classList.add('empty-guide');
      workspace.append(guide);
      return workspace;
    }
    const summary = el('section', 'attention-summary');
    const copy = el('div', 'attention-summary-copy');
    copy.append(el('strong', null, `${total} élément${total === 1 ? '' : 's'} à traiter`),
      el('span', 'muted', 'Triés par impact, urgence puis ancienneté.'));
    const metrics = el('div', 'attention-summary-metrics');
    metrics.append(
      el('span', critical ? 'attention-pill critical' : 'attention-pill', `${critical} critique${critical === 1 ? '' : 's'}`),
      el('span', 'attention-pill', `${pending.length} décision${pending.length === 1 ? '' : 's'}`),
      el('span', 'attention-pill', `${alerts.length} alerte${alerts.length === 1 ? '' : 's'}`),
      el('span', 'attention-pill', `${degraded.length} processus`),
    );
    summary.append(copy, metrics);
    workspace.append(summary);
    workspace.append(attentionGroup('Décisions à valider', pending, approvalCard,
      'Aucune validation en attente.', '#/decisions', 'Voir les décisions'));
    workspace.append(attentionGroup('Alertes actives', alerts, alertCard,
      'Aucune alerte active.', '#/alerts', 'Voir les alertes'));
    workspace.append(attentionGroup('Processus dégradés', degraded, processAttentionCard,
      'Tous les processus mesurés sont opérationnels.', '#/processes', 'Voir les processus'));
    return workspace;
  });
}

/* ── Pages vides ───────────────────────────────────────────────────────── */

const PERIOD_LABELS = { '15m': '15 dernières minutes', '1h': 'dernière heure', '6h': '6 dernières heures', '24h': '24 dernières heures', '7d': '7 derniers jours' };

/** La page vide d'une liste a besoin de l'instantané pour savoir si un cycle a jamais tourné. */
async function withSnapshot(rows) {
  const [result] = await Promise.all([rows, current() || refresh().catch(() => null)]);
  return result;
}

function narrowed(context) {
  return Boolean(context.process) || context.period !== 'all';
}

function widenContext(reload) {
  setOperatorContext({ process: '', period: 'all' });
  $('#context-process').value = '';
  $('#context-period').value = 'all';
  reload();
}

/**
 * La page vide dit la cause réelle, dans cet ordre : rien n'a jamais été analysé, puis le filtre
 * écarte tout, puis il n'y a vraiment rien. « Élargissez la période » s'affichait sur une
 * installation qui n'avait jamais tourné, filtres déjà sur « Tous » : un conseil qui ne pouvait
 * rien changer.
 *
 * @param data instantané de supervision, `null` s'il n'est pas encore lu — le cas « jamais
 *        analysé » ne se décide alors pas, plutôt que d'être affirmé à tort
 * @param idle ce que la vue dit quand rien ne filtre et que rien n'existe : [message, détail, action]
 */
function emptyView({ data, noun, reload, idle }) {
  if (data && !data.agent?.lastCycleAt) {
    return empty('Aucun cycle exécuté.', 'L’agent remplira cette vue après sa première analyse.', cycleAction());
  }
  const context = operatorContext();
  if (narrowed(context)) {
    const scope = [context.process && `processus ${current()?.processes?.find((row) => row.processId === context.process)?.name || context.process}`,
      PERIOD_LABELS[context.period]].filter(Boolean).join(' · ');
    return empty(`${noun} dans ce contexte.`, `Filtre actif : ${scope}.`,
      { label: 'Afficher toute la période', onClick: () => widenContext(reload) });
  }
  return empty(...idle);
}

/* ── Cockpit incident et explorateur de preuves ─────────────────────────────── */

export async function incidents() {
  await render($('#incident-workspace'), async () => {
    const data = contextual(await refresh());
    const context = operatorContext();
    const history = (await api(`${BASE}/decisions`).catch(() => data.pending || []))
      .filter((item) => matchesOperatorProcess(item, context) && inOperatorPeriod(operatorTimestamp(item), context));
    return { data, history };
  }, ({ data, history }) => {
    const host = $('#incident-workspace');
    // Le sondage relit toutes les 15 s, un cycle passe toutes les cinq minutes : redessiner à
    // l'identique refermait les preuves en cours de lecture et effaçait les changements Kafka lus.
    const kept = drawnIncident?.node.parentNode === host && drawnIncident.signature === incidentSignature(data, history);
    if (kept) return drawnIncident.node;
    const open = openEvidence(host);
    const node = incidentWorkspace(data, history);
    open.forEach((id) => { const proof = evidenceById(node, id); if (proof) proof.open = true; });
    drawnIncident = { node, signature: incidentSignature(data, history) };
    return node;
  });
}

let drawnIncident = null;

/** Tout ce que la fiche affiche ; l'heure du relevé en fait partie, les âges relatifs vieillissent seuls. */
const incidentSignature = (data, history) => JSON.stringify([params().get('incident'), data.agent?.lastCycleAt,
  data.lastCycle?.id, data.processes, data.alerts, data.incidents, data.business, history]);
const openEvidence = (host) => [...host.querySelectorAll('.evidence-node[open]')].map((node) => node.dataset.alert);
const evidenceById = (root, id) => [...root.querySelectorAll('.evidence-node')].find((node) => node.dataset.alert === id);

function incidentWorkspace(data, decisionHistory) {
  const candidates = incidentCandidates(data);
  if (!candidates.length) {
    if (!data.processesMonitored) return empty('Aucun processus à examiner.',
      'Préparez un processus surveillé pour que l’agent puisse rechercher des anomalies.',
      { href: '#/chat?creation=process', label: 'Préparer un processus' });
    if (!data.agent?.lastCycleAt) return empty('Aucun cycle exécuté.',
      'L’agent pourra afficher les incidents après sa première analyse.', cycleAction());
    return empty('Aucun incident actif.',
      'Les processus surveillés n’ont pas d’incident actif au dernier cycle.',
      { href: '#/overview', label: 'Voir la synthèse' });
  }
  const selectedId = params().get('incident');
  const selected = candidates.find((candidate) => candidate.id === selectedId) || candidates[0];
  if (selected.id !== selectedId) setParams({ incident: selected.id }, true);

  const layout = el('div', 'incident-cockpit');
  const queue = el('nav', 'incident-queue');
  queue.setAttribute('aria-label', 'Incidents actifs');
  queue.append(el('h2', null, `Incidents actifs · ${candidates.length}`));
  candidates.forEach((candidate) => {
    const button = el('button', candidate.id === selected.id ? 'incident-choice selected' : 'incident-choice');
    button.type = 'button';
    button.setAttribute('aria-pressed', String(candidate.id === selected.id));
    button.append(stateTag(candidate.severity), el('span', 'incident-kind', candidate.kind), el('strong', null, candidate.title),
      ageText('muted', candidate.detectedAt, `${candidate.alerts.length} symptôme(s) · `));
    const evidenceCount = candidate.alerts.reduce((count, alert) => count + (alert.observations?.length || 0), 0);
    button.append(el('span', 'incident-choice-evidence',
      `${evidenceCount} observation(s) · ${candidate.severity === 'ERROR' ? 'État en erreur' : 'À examiner'}`));
    button.dataset.state = candidate.severity;
    button.addEventListener('click', () => {
      setParams({ incident: candidate.id });
      const node = incidentWorkspace(data, decisionHistory);
      drawnIncident = { node, signature: incidentSignature(data, decisionHistory) };
      $('#incident-workspace').replaceChildren(node);
    });
    queue.append(button);
  });
  layout.append(queue, incidentDetail(selected, data, decisionHistory));
  return layout;
}

function incidentCandidates(data) {
  const alerts = data.alerts || [];
  const claimed = new Set();
  const correlated = (data.incidents || []).map((incident) => {
    const alertIds = new Set(incident.alertIds || []);
    const related = alerts.filter((alert) => alertIds.has(alert.id));
    related.forEach((alert) => claimed.add(alert.id));
    return {
      id: `cycle:${incident.cycleId}`,
      cycleId: incident.cycleId,
      // « Regroupement corrélé » et non « incident » : la seule concomitance dans un cycle, sans
      // cause établie (CorrelatedIncident). L'appeler incident lui prêterait une unité qu'il n'a pas.
      kind: 'Regroupement corrélé',
      title: `${incident.processCount} processus touchés simultanément`,
      severity: incident.severity,
      detectedAt: incident.detectedAt,
      alerts: related,
      processNames: incident.processNames,
      hypothesis: 'La concomitance signale une cause commune possible ; elle ne l’établit pas.',
    };
  });
  const standalone = alerts.filter((alert) => !claimed.has(alert.id)).map((alert) => ({
    id: `alert:${alert.id}`,
    cycleId: null,
    kind: 'Alerte active',
    title: alert.title,
    severity: alert.severity,
    detectedAt: alert.lastSeenAt,
    alerts: [alert],
    processNames: [alert.processName],
    hypothesis: alert.analysis || 'Analyse en attente.',
  }));
  // À gravité égale, le processus déclaré le plus critique d'abord — comme côté serveur pour les alertes.
  const rank = (incident) => Math.min(...incident.alerts.map((alert) => criticalityRank(businessOf(alert.processId))), Infinity);
  return [...correlated, ...standalone].sort((left, right) =>
    Number(right.severity === 'ERROR') - Number(left.severity === 'ERROR')
      || rank(left) - rank(right)
      || String(right.detectedAt).localeCompare(String(left.detectedAt)));
}

function incidentDetail(incident, data, decisionHistory) {
  const detail = el('article', 'incident-detail');
  detail.dataset.state = incident.severity;
  const head = el('header', 'incident-detail-head');
  const copy = el('div');
  copy.append(el('span', 'panel-kicker', incident.cycleId ? `${incident.kind} · cycle ${incident.cycleId}` : incident.kind));
  copy.append(el('h2', null, incident.title));
  copy.append(ageText('muted', incident.detectedAt, `${incident.processNames.join(', ')} · détecté `, '', 'p'));
  head.append(copy, contextChatButton('Interroger l’agent', `Incident · ${incident.title}`,
    incidentContext(incident), incident.id, 'primary'));
  detail.append(head, el('p', 'incident-hypothesis', incident.hypothesis));

  const related = relatedDecisions(incident, decisionHistory);
  const evidenceCount = incident.alerts.reduce((count, alert) => count + (alert.observations?.length || 0), 0);
  const facts = el('div', 'incident-facts');
  facts.append(el('span', null, `${incident.alerts.length} symptôme(s) actif(s)`),
    el('span', null, `${evidenceCount} observation(s) documentée(s)`),
    el('span', null, related.some((decision) => decision.status === 'PENDING_APPROVAL')
      ? 'Décision à valider' : incident.alerts.some((alert) => alert.recommendation)
        ? 'Recommandation disponible' : 'Investigation à poursuivre'));
  detail.append(facts);
  // Avant l'action proposée : ce qui s'est passé, et dans quel ordre, est ce qui permet de la juger.
  const chronology = incidentSection('Chronologie', 'Du premier symptôme au dernier relevé connu.');
  chronology.append(incidentLanes(incident, data.lastCycle, related));
  detail.append(chronology);
  detail.append(recommendedActionSection(incident, related));

  const symptoms = incidentSection('Symptômes actifs', 'Ce que le dernier état confirme');
  if (incident.alerts.length) incident.alerts.forEach((alert) => symptoms.append(incidentSymptom(alert)));
  else symptoms.append(empty('Aucune alerte active correspondante.',
    'La corrélation du cycle reste visible, mais ses alertes ne sont plus actives.'));
  detail.append(symptoms);

  const evidence = incidentSection('Explorateur de preuves',
    'Chaque conclusion reste reliée à ses observations, sa fraîcheur et sa couverture.');
  if (incident.alerts.length) incident.alerts.forEach((alert) =>
    evidence.append(evidenceNode(alert, data.processes || [])));
  else evidence.append(empty('Aucune preuve active à explorer.'));
  detail.append(evidence);

  const decisionsSection = incidentSection('Décisions liées',
    'Actions proposées ou déjà tranchées pour les processus concernés.');
  if (!related.length) decisionsSection.append(empty('Aucune décision liée.'));
  related.slice(0, 6).forEach((decision) => decisionsSection.append(incidentDecision(decision)));
  detail.append(decisionsSection);

  return detail;
}

function recommendedActionSection(incident, related) {
  const section = incidentSection('Prochaine action recommandée',
    'Une proposition exploitable, avec son fondement, son impact et le niveau de confiance.');
  const pending = (related || []).find((decision) => decision.status === 'PENDING_APPROVAL');
  const recommendedAlert = [...incident.alerts]
    .filter((alert) => alert.recommendation)
    .sort((left, right) => (right.confidence || 0) - (left.confidence || 0))[0];

  if (!pending && !recommendedAlert) {
    section.append(empty('Aucune action proposée.',
      'L’incident reste observable sans inventer de remédiation : poursuivez l’investigation avec l’agent.'));
    section.append(contextChatButton('Investiguer avec l’agent', `Incident · ${incident.title}`,
      incidentContext(incident), incident.id, 'primary'));
    return section;
  }

  const card = el('article', 'recommended-action');
  if (pending) {
    card.dataset.state = 'PENDING';
    card.append(
      stateTag('PENDING', 'Validation requise'),
      el('h4', null, pending.action),
      definition('Pourquoi', el('span', null, pending.context || pending.objective || incident.hypothesis || '—')),
      definition('Impact estimé', el('span', null, pending.estimatedImpact || 'Non renseigné')),
      confidenceBar(pending.confidence, pending.observations?.length),
    );
    card.append(decisionActions(pending));
  } else {
    card.dataset.state = recommendedAlert.severity;
    card.append(
      stateTag(recommendedAlert.severity, 'Recommandation'),
      el('h4', null, recommendedAlert.recommendation),
      definition('Pourquoi', el('span', null, recommendedAlert.analysis || recommendedAlert.title)),
      // Aucune décision, donc aucune estimation : le dire plutôt que d'annoncer une valeur à venir.
      definition('Impact estimé', el('span', 'muted', 'Non estimé : aucune action n’a encore été proposée')),
      confidenceBar(recommendedAlert.confidence, recommendedAlert.observations?.length),
    );
    const actions = el('div', 'row-end');
    const inspect = el('button', 'ghost', 'Examiner');
    inspect.type = 'button';
    inspect.setAttribute('aria-label', `Examiner : ${recommendedAlert.title}`);
    inspect.addEventListener('click', () => openAnomaly(recommendedAlert));
    actions.append(inspect, contextChatButton('Investiguer', `Alerte · ${recommendedAlert.title}`,
      alertContext(recommendedAlert), `alert:${recommendedAlert.id}`, 'primary'));
    card.append(actions);
  }
  section.append(card);
  return section;
}

function incidentSection(title, subtitleText) {
  const section = el('section', 'incident-section');
  section.append(el('h3', null, title), el('p', 'hint', subtitleText));
  return section;
}

function incidentSymptom(alert) {
  const item = el('div', 'incident-symptom');
  item.append(stateTag(alert.severity), el('strong', null, alert.title),
    el('span', 'muted', `${alert.processName} · ${alert.occurrences || 1} relevé(s)`));
  const inspect = el('button', 'ghost', 'Examiner');
  inspect.type = 'button';
  inspect.setAttribute('aria-label', `Examiner : ${alert.title}`);
  inspect.addEventListener('click', () => openAnomaly(alert));
  const actions = el('div', 'symptom-actions');
  actions.append(inspect);
  const take = takeAlertButton(alert);
  if (take) actions.append(take);
  item.append(actions);
  const business = businessLine(alert.processId);
  if (business) item.append(business);
  const followed = followUpLine(alert.handling);
  if (followed) item.append(followed);
  return item;
}

const takeAlertButton = (alert) => takeButton({ episodeId: alert.handling?.episodeId, title: alert.title,
  owner: alert.handling?.owner }, redrawAlerts);

/** Un geste de suivi se voit partout où l'alerte est affichée, sans attendre le sondage. */
async function redrawAlerts() {
  await refresh();
  if (!$('#view-incidents').hidden) await incidents();
  if (!$('#view-alerts').hidden) await alerts();
  if (!$('#view-attention').hidden) await attentionView();
}

/** Les noms Kafka des mesures et de l'analyse ouvrent leur flux. */
const linkEvidence = (host) => linkNames(host.querySelectorAll('.observations > li, .observations .value, .evidence-text'));

function evidenceNode(alert, processes) {
  const process = processes.find((candidate) => candidate.processId === alert.processId);
  const node = el('details', 'evidence-node');
  node.dataset.alert = alert.id;
  const summary = el('summary');
  summary.append(stateTag(alert.severity), el('strong', null, alert.title),
    el('span', 'muted', `${alert.observations?.length || 0} observation(s)`));
  node.append(summary);
  const body = el('div', 'evidence-body');
  const provenance = el('div', 'evidence-provenance');
  provenance.append(
    definition('Source', el('span', null, `Supervision · ${alert.processName}`)),
    definition('Fraîcheur', ageText(null, alert.lastSeenAt, '', ` (${stamp(alert.lastSeenAt)})`)),
    definition('Couverture', process?.coverage ? coverageTag(process.coverage) : el('span', 'muted', 'Non renseignée')),
    definition('Nature', el('span', null, alert.observations?.length ? 'Faits observés + analyse' : 'Analyse sans mesure structurée')),
  );
  body.append(provenance);
  if (alert.observations?.length) {
    const observations = el('ul', 'observations');
    alert.observations.forEach((observation) => {
      // L'outil cité est ce qui a permis de retenir l'anomalie : le montrer laisse vérifier la mesure.
      observations.append(el('li', null, observation.tool
        ? `${observation.label} : ${observation.value} — ${observation.tool}`
        : `${observation.label} : ${observation.value}`));
    });
    body.append(observations);
  } else {
    body.append(empty('Aucune mesure structurée.', 'La conclusion ne doit pas être lue comme une preuve mesurée.'));
  }
  body.append(el('p', 'evidence-text', alert.analysis || 'Aucune analyse fournie.'));
  if (alert.probableCause) body.append(el('p', 'muted evidence-text', `Cause probable : ${alert.probableCause}`));
  // À l'ouverture seulement : relever le broker pour des preuves repliées ne servirait personne.
  node.addEventListener('toggle', () => { if (node.open) linkEvidence(body); });
  const raw = el('details', 'evidence-raw technical-id');
  raw.append(el('summary', null, 'Données brutes'), el('pre', 'dump', JSON.stringify({
    id: alert.id, processId: alert.processId, observations: alert.observations,
    firstSeenAt: alert.firstSeenAt, lastSeenAt: alert.lastSeenAt, confidence: alert.confidence,
    probableCause: alert.probableCause, recommendation: alert.recommendation,
    knowledgeReference: alert.knowledgeReference, pendingDecisionId: alert.pendingDecisionId,
    decisionIds: alert.decisionIds,
  }, null, 2)));
  body.append(raw);
  node.append(body);
  return node;
}

function relatedDecisions(incident, decisions) {
  const decisionIds = new Set(incident.alerts.flatMap((alert) => [
    ...(alert.decisionIds || []),
    alert.pendingDecisionId,
  ].filter(Boolean)));
  return (decisions || []).filter((decision) => decisionIds.has(decision.id))
    .sort((left, right) => String(right.decidedAt).localeCompare(String(left.decidedAt)));
}

function incidentDecision(decision) {
  const card = el('div', 'incident-decision');
  card.append(stateTag(DECISION_STATES[decision.status], DECISION_LABELS[decision.status] || decision.status),
    el('strong', null, decision.action), el('span', 'muted', `${decision.processName} · ${stamp(decision.decidedAt)}`));
  const open = el('button', 'ghost', 'Comprendre');
  open.type = 'button';
  open.addEventListener('click', () => openDecision(decision.id));
  card.append(open);
  return card;
}

/**
 * Timeline corrélée de l'incident : symptômes, cycle de l'agent, décisions et déploiements sur une
 * même bande de temps. Les changements Kafka et les propriétaires déclarés ne s'y ajoutent qu'à la
 * demande, pour un topic choisi : un incident ne dit pas quels topics il touche, et en deviner un
 * ferait lire une coïncidence comme une cause.
 */
function incidentLanes(incident, lastCycle, related) {
  const host = el('div', 'incident-lanes');
  const symptoms = incident.alerts.flatMap((alert) => [
    { at: alert.firstSeenAt, label: alert.title, state: alert.severity === 'ERROR' ? 'ERROR' : 'WARNING',
      detail: `${alert.processName} · premier relevé` },
    ...(alert.lastSeenAt && alert.lastSeenAt !== alert.firstSeenAt
      ? [{ at: alert.lastSeenAt, label: alert.title, state: alert.severity === 'ERROR' ? 'ERROR' : 'WARNING',
        detail: `${alert.processName} · encore actif` }] : []),
  ]);
  const cycle = lastCycle && (!incident.cycleId || lastCycle.id === incident.cycleId)
    ? (lastCycle.events || []).map((event) => ({ at: event.at, label: event.label, state: 'RUNNING', detail: event.detail }))
    : [];
  const decisions = related.slice(0, 12).map((decision) => ({ at: decision.decidedAt, label: decision.action,
    state: DECISION_STATES[decision.status] || 'UNKNOWN', detail: `${decision.processName} · ${DECISION_LABELS[decision.status] || decision.status}` }));
  const lanes = [
    { label: 'Symptômes', events: symptoms },
    { label: 'Cycle de l’agent', events: cycle },
    { label: 'Décisions', events: decisions },
  ];
  const drawn = el('div');
  // Chaque source garde sa piste et sa phrase : relire les changements d'un topic n'efface pas les déploiements.
  const extra = { deployments: null, changes: null };
  const notes = {
    deployments: 'Déploiements : lecture en cours.',
    changes: 'Les changements Kafka (configuration, partitions, offsets, membres) et les propriétaires déclarés s’ajoutent pour un topic choisi ci-dessous.',
  };
  const draw = () => drawn.replaceChildren(correlatedTimeline(
    [...lanes, extra.deployments, extra.changes].filter(Boolean),
    { note: [notes.deployments, notes.changes].filter(Boolean)
      .map((note) => (/[.!?]$/.test(note.trim()) ? note : `${note}.`)).join(' ') }));
  draw();
  host.append(drawn);

  const since = incident.alerts.map((alert) => alert.firstSeenAt).filter(Boolean).sort()[0] || incident.detectedAt;
  // Une heure avant le premier symptôme : un changement qui le précède de peu est celui qu'on cherche.
  const from = since ? new Date(Date.parse(since) - 3_600_000).toISOString() : '';
  (async () => {
    let reading;
    try {
      reading = await api(`/api/agent/kafka/deployments?since=${encodeURIComponent(from)}`);
    } catch (error) {
      reading = { unavailable: error.message || 'lecture en échec' };
    }
    const { lane, note } = deploymentLane(reading);
    extra.deployments = lane;
    notes.deployments = note;
    draw();
  })();

  const form = el('form', 'incident-changes');
  const select = document.createElement('select');
  select.setAttribute('aria-label', 'Topic dont lire les changements Kafka');
  select.append(new Option('Choisir un topic…', ''));
  let listed = false;
  select.addEventListener('focus', async () => {
    if (listed) return;
    listed = true;
    try {
      const reading = await api('/api/agent/kafka/topics');
      (reading.topics || []).forEach((topic) => select.append(new Option(topic.name, topic.name)));
    } catch {
      listed = false;
    }
  });
  const submit = el('button', 'ghost compact', 'Lire les changements Kafka');
  submit.type = 'submit';
  const owners = el('div', 'incident-owners');
  owners.setAttribute('aria-live', 'polite');
  form.append(select, submit);
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!select.value) return;
    await busy(submit, async () => {
      const topic = select.value;
      topology.load().catch(() => ({ disabled: true }))
        .then((declared) => owners.replaceChildren(ownersView(declaredOwners(declared, topic), topic)));
      const reading = await api(`/api/agent/kafka/changes?topic=${encodeURIComponent(select.value)}${from ? `&since=${encodeURIComponent(from)}` : ''}`);
      if (reading.unavailable) {
        extra.changes = null;
        notes.changes = `Changements Kafka indisponibles : ${reading.unavailable}`;
        draw();
        return;
      }
      const changes = (reading.data?.changes || []).map((change) => ({
        at: change.observedBy, state: ['OFFSETS_MOVED_BACK', 'TOPIC_DELETED', 'GROUP_DISAPPEARED', 'MEMBERS_LEFT'].includes(change.kind) ? 'WARNING' : 'PENDING',
        label: `${changeKindLabel(change.kind)}${change.subject && change.subject !== change.topic ? ` · ${change.subject}` : ''}`,
        detail: `${change.before ?? '∅'} → ${change.after ?? '∅'}, observé entre ${stamp(change.observedAfter)} et ${stamp(change.observedBy)}`,
      }));
      const coverage = coverageSentence(reading.coverage);
      const note = changes.length
        ? 'Un changement est daté par l’intervalle entre deux relevés de l’Explorer, pas à l’instant où il s’est produit : une corrélation, pas une cause.'
        : 'Aucun changement relevé sur ce topic dans la fenêtre.';
      extra.changes = { label: `Changements Kafka (${topic})`, events: changes };
      notes.changes = coverage ? `${note} ${coverage.text}` : note;
      draw();
    });
  });
  host.append(form, owners);
  return host;
}

/** Les propriétaires déclarés autour d'un topic : une équipe par service, jamais un responsable désigné. */
function ownersView({ owners, note }, topic) {
  const box = el('div', 'incident-owners-list');
  box.append(el('h4', null, `Propriétaires déclarés · ${topic}`));
  if (owners.length) {
    const list = el('ul', 'compact-list');
    owners.forEach((entry) => {
      const item = el('li');
      item.append(el('strong', null, entry.owner || 'équipe non déclarée'),
        el('span', 'muted', ` · ${entry.service} (${entry.roles.join(' et ')})`));
      list.append(item);
    });
    box.append(list);
  }
  box.append(el('p', 'hint', note));
  return box;
}

/** L'heure absolue et le fuseau : « il y a 42 min » ne veut plus rien dire dans une conversation reprise. */
const seenLine = (alert) => alert.firstSeenAt
  && `Vu depuis ${alert.firstSeenAt}, dernier relevé ${alert.lastSeenAt || alert.firstSeenAt}, ${alert.occurrences || 1} relevé(s).`;

/** L'outil suit la mesure : c'est lui que l'agent doit rappeler pour la vérifier. */
const measuresLine = (alert) => alert.observations?.length && `Observations : ${alert.observations
  .map((item) => `${item.label}=${item.value}${item.tool ? ` [${item.tool}]` : ''}`).join(', ')}.`;

const incidentContext = (incident) => [
  `Analyse l’incident « ${incident.title} ».`,
  `Gravité : ${incident.severity}. Processus : ${incident.processNames.join(', ')}.`,
  incident.cycleId && `Cycle : ${incident.cycleId}.`,
  ...incident.alerts.map((alert) => [
    `Symptôme : ${alert.title} sur ${alert.processName} (${alert.processId}).`,
    seenLine(alert),
    alert.analysis && `Analyse actuelle : ${alert.analysis}`,
    alert.probableCause && `Cause probable, non établie : ${alert.probableCause}`,
    measuresLine(alert),
    followUpContext(alert.handling),
  ].filter(Boolean).join(' ')),
  'Distingue les faits, les hypothèses et les prochaines actions.',
].filter(Boolean).join('\n');

function attentionGroup(title, items, card, emptyMessage, href, label) {
  const section = el('section', 'attention-group');
  const head = el('header');
  head.append(el('h2', null, title), el('span', 'attention-count', String(items.length)));
  section.append(head);
  if (!items.length) {
    section.append(empty(emptyMessage, null, { href, label }));
  } else {
    const list = el('div', 'attention-list');
    items.forEach((item) => list.append(card(item)));
    section.append(list);
  }
  return section;
}

function processAttentionCard(process) {
  const card = el('article', 'card compact-card');
  card.dataset.state = process.state;
  const before = cycleBaseline(current())?.processes?.find((row) => row.processId === process.processId);
  if (before && before.state !== process.state) {
    card.append(el('span', 'process-change-label', `${before.state} → ${process.state} au dernier cycle`));
    if (animateCycleChanges) card.classList.add('just-changed');
  }
  const head = el('header');
  head.append(el('h3', null, process.name), stateTag(process.state));
  card.append(head, el('p', 'muted', process.note || `Dernier relevé : ${clockTime(process.lastRun)}`));
  const inspect = el('button', 'ghost', 'Examiner');
  inspect.type = 'button';
  inspect.addEventListener('click', () => openProcess(process));
  card.append(inspect);
  return card;
}

function renderOverviewHero(data) {
  $('#overview-summary').textContent = heroSummary(data);
  renderHeroCycle(data);
}

function renderHeroCycle(data) {
  const { label, tone } = heroCycle(data, stamp);
  const host = $('#overview-cycle');
  host.classList.toggle('is-running', tone === 'running');
  host.dataset.tone = tone;
  const text = $('#overview-cycle-label');
  // Le motif détaillé vit dans le déroulé du cycle : le lien y mène plutôt que de le recopier.
  if (tone === 'error') {
    const link = el('a', null, 'Voir le déroulé');
    link.href = '#/audit';
    text.replaceChildren(document.createTextNode(`${label} · `), link);
  } else {
    text.textContent = label;
  }
}

function cycleBaseline(data) {
  const cycle = data.agent?.lastCycleId || data.agent?.lastCycleAt;
  return cycle && cycle === comparedCycle && previousCycle ? contextual(previousCycle) : null;
}

function delta(value, previous) {
  if (!Number.isFinite(value) || !Number.isFinite(previous)) return 'Comparaison indisponible';
  const difference = value - previous;
  return difference === 0 ? 'Stable depuis le cycle précédent'
    : `${difference > 0 ? '+' : '−'}${Math.abs(difference)} depuis le cycle précédent`;
}

function kpis(data, before) {
  const wrap = el('div', 'kpis-grid');
  wrap.append(
    kpi('Processus surveillés', data.processesMonitored, subtitle(data), '#/processes', null, 'processes',
      before && delta(data.processesMonitored, before.processesMonitored),
      stateShare({ OK: data.processesOk, WARNING: data.processesWarning, ERROR: data.processesError, UNKNOWN: data.processesUnknown })),
    kpi('Dernière analyse', clockTime(data.agent.lastCycleAt),
      data.agent.staleSince ? 'Données potentiellement obsolètes' : ago(data.agent.lastCycleAt) || 'Jamais',
      '#/audit', data.agent.staleSince ? 'WARNING' : null, 'cycle', null,
      cycleTrend('Durée du cycle', (cycle) => (cycle.measured ? cycle.durationMillis : null), duration)),
    // Un cycle en échec — ou aucun cycle — n'a rien relevé : « 0 · Aucune au dernier cycle » se
    // lisait comme un relevé sain. Une mesure absente se dit « non mesuré », avec sa raison.
    kpi('Alertes actives', unmeasuredAlerts(data) ? 'Non mesuré' : data.anomaliesDetected,
      lastCycleFailed(data) ? 'Non relevées : dernier cycle en échec'
        : !data.agent?.lastCycleAt ? 'Non relevées : aucun cycle exécuté'
          : data.anomaliesDetected ? 'Encore vues au dernier cycle' : 'Aucune au dernier cycle',
      '#/alerts', lastCycleFailed(data) ? 'ERROR' : data.anomaliesDetected ? 'WARNING' : null, 'alerts',
      before && delta(data.anomaliesDetected, before.anomaliesDetected),
      // Les cycles comptent tous les processus : sous un contexte réduit à un seul, la tendance mentirait.
      operatorContext().process ? null : cycleTrend('Anomalies par cycle', (cycle) => cycle.anomaliesDetected)),
    kpi('Actions en attente', data.pendingApprovals,
      data.pendingApprovals ? 'À valider' : 'Rien à valider',
      '#/decisions', data.pendingApprovals ? 'PENDING' : null, 'decisions',
      before && delta(data.pendingApprovals, before.pendingApprovals)),
  );
  return wrap;
}

const cycleTrend = (label, read, format) => cycleBars((history?.cycles || []).map(read), { label, format });

const unmeasuredAlerts = (data) => !data.anomaliesDetected && (lastCycleFailed(data) || !data.agent?.lastCycleAt);

const subtitle = (data) =>
  [`${data.processesOk} OK`, data.processesWarning && `${data.processesWarning} attention`,
    data.processesError && `${data.processesError} erreur`,
    data.processesUnknown && `${data.processesUnknown} inconnu`]
    .filter(Boolean).join(' · ') || 'Aucun déclaré';

function kpi(label, value, detail, href, state, kind, change, graphic) {
  // Chaque KPI conduit au détail qu'il annonce : un compteur sans issue oblige à chercher.
  const card = el('a', 'kpi');
  card.href = href;
  card.dataset.kind = kind;
  card.append(kpiIcon(kind));
  const valueLine = el('span', 'kpi-value-line');
  // Même règle que les pastilles : la couleur de la bordure ne porte jamais le sens seule,
  // le glyphe l'accompagne jusque dans le chiffre.
  if (state) {
    card.dataset.state = state;
    valueLine.append(el('span', 'kpi-mark', stateMark(state)));
  }
  const strong = el('strong', 'kpi-value', value);
  if (value === 'Non mesuré') strong.dataset.unmeasured = 'true';
  valueLine.append(strong);
  if (graphic) valueLine.append(graphic);
  card.append(el('span', 'kpi-label', label), valueLine, el('span', 'kpi-detail', detail));
  if (change) {
    const changeTag = el('span', 'kpi-change', change);
    if (animateCycleChanges && !change.startsWith('Stable')) changeTag.classList.add('just-changed');
    card.append(changeTag);
  }
  return card;
}

function kpiIcon(kind) {
  const paths = {
    processes: ['M5 6.5h14v11H5z', 'M5 10.2h14M5 13.8h14'],
    cycle: ['M12 7v5l3 2', 'M19 12a7 7 0 1 1-2.05-4.95'],
    alerts: ['M12 4 21 19H3Z', 'M12 9.5v4M12 16.5h.01'],
    decisions: ['M12 4 20 12 12 20 4 12Z', 'm9.5 12 1.6 1.6 3.4-3.7'],
  };
  const wrap = el('span', 'kpi-icon');
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  for (const value of paths[kind] || []) {
    const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    path.setAttribute('d', value);
    svg.append(path);
  }
  wrap.append(svg);
  return wrap;
}

/**
 * Plusieurs processus distincts en anomalie au même cycle, groupés en un seul signal — voir
 * SupervisionService.incidents. Une heuristique grossière et assumée : la seule concomitance,
 * jamais une cause établie, ce que le libellé dit explicitement plutôt que de suggérer un diagnostic.
 */
function incidentBanners(incidents) {
  return (incidents || []).map((incident) => {
    const banner = el('div', incident.severity === 'ERROR' ? 'banner danger' : 'banner');
    banner.append(el('span', null, `Regroupement corrélé : ${incident.processCount} processus en anomalie au même cycle `
      + `(${incident.processNames.join(', ')}). Cause commune possible, pas un diagnostic.`));
    // Le lien porte le nom de la vue où il mène : « cockpit » n'était écrit nulle part ailleurs.
    const open = el('a', 'ghost', 'Voir le regroupement');
    open.href = `#/incidents?incident=${encodeURIComponent(`cycle:${incident.cycleId}`)}`;
    banner.append(open);
    return banner;
  });
}

/** Au-delà, la file repousserait la carte des flux et les risques sous la ligne de flottaison. */
const ATTENTION_SHOWN = 5;

function attentionLine({ state, label, title, meta, processId, verb, primary, open, approval }) {
  const row = el('article', approval ? 'card approval attention-row' : 'card attention-row');
  row.dataset.state = state;
  const copy = el('div', 'attention-copy');
  copy.append(el('h3', null, title), el('p', 'muted', meta));
  const business = businessLine(processId);
  if (business) copy.append(business);
  const button = el('button', primary ? 'primary' : 'ghost', verb);
  button.type = 'button';
  // Répété une fois par ligne : sans libellé, un lecteur d'écran n'entend que le verbe.
  button.setAttribute('aria-label', `${verb} : ${title}`);
  button.addEventListener('click', open);
  row.append(stateTag(state, label), copy, button);
  return row;
}

/**
 * La file ne tranche pas : « Décider » ouvre la fiche, où l'appel exact, les preuves et le niveau de
 * risque précèdent les boutons. Approuver depuis une ligne ferait passer un clic avant sa lecture.
 */
function decisionLine(decision) {
  return attentionLine({ state: 'PENDING', label: 'À valider', title: decision.action, approval: true,
    meta: [decision.processName, decision.expiresAt && `expire ${ago(decision.expiresAt)}`].filter(Boolean).join(' · '),
    processId: decision.processId, verb: 'Décider', primary: true, open: () => openDecision(decision.id) });
}

function alertLine(alert) {
  return attentionLine({ state: alert.severity, title: alert.title,
    meta: [alert.processName, alert.occurrences > 1 && `vue ${alert.occurrences} fois`, ago(alert.firstSeenAt)].filter(Boolean).join(' · '),
    processId: alert.processId, verb: 'Examiner', open: () => openAnomaly(alert) });
}

function attention(data) {
  const pending = data.pending || [];
  const alerts = data.alerts || [];
  if (!pending.length && !alerts.length) {
    if (!data.processesMonitored) return empty('Aucun processus sous surveillance.',
      'Déclarez un processus pour commencer à recevoir des alertes et des décisions.',
      { href: '#/chat?creation=process', label: 'Préparer un processus' });
    if (!data.agent?.lastCycleAt) return empty('Premier relevé en attente.',
      'Lancez une analyse pour connaître l’état de vos processus.', cycleAction());
    return empty('Aucune alerte ni décision en attente.',
      `Dernière analyse : ${clockTime(data.agent.lastCycleAt)}. Les processus restent consultables.`,
      { href: '#/processes', label: 'Voir les processus' });
  }
  const rows = [
    ...pending.map(decisionLine),
    // Une alerte déjà portée par une demande de validation n'est pas répétée en dessous.
    ...alerts.filter((alert) => !pending.some((decision) => decision.id === alert.pendingDecisionId)).map(alertLine),
  ];
  const list = el('div', 'attention-rows');
  list.append(...rows.slice(0, ATTENTION_SHOWN));
  if (rows.length <= ATTENTION_SHOWN) return list;
  const all = el('a', 'ghost', `Voir les ${rows.length} éléments à traiter`);
  all.href = '#/attention';
  return frag(list, all);
}

function timeline(cycle) {
  if (!cycle) {
    if (!current()?.processes?.length) return empty('Le premier cycle attend un processus.',
      'Déclarez un processus avant de lancer son analyse.',
      { href: '#/chat?creation=process', label: 'Préparer un processus' });
    return empty('Aucun cycle exécuté.', 'Le premier relevé donnera ici les étapes observées.', cycleAction());
  }
  const list = el('ol', 'timeline');
  for (const event of cycle.events) {
    const item = el('li');
    item.append(el('span', 'time', clockTime(event.at)));
    item.append(el('span', 'label', event.label));
    if (event.detail) item.append(el('span', 'detail', event.detail));
    list.append(item);
  }
  if (cycle.failure) list.classList.add('failed');
  return list;
}

/* ── Processus ─────────────────────────────────────────────────────────── */

export async function processes() {
  await render($('#processes-table'), async () => contextual(await refresh()),
    (data) => processTable(filtered(data.processes), openProcess));
}

// Lus dans l'URL, pas dans une variable de module : un rechargement ou un lien partagé retrouve
// l'écran tel qu'il était.
const processFilter = () => params().get('etat') || stored(PROCESS_FILTER_STORAGE, {}).state || 'ALL';
const processQuery = () => (params().get('q') ?? stored(PROCESS_FILTER_STORAGE, {}).query ?? '').toLowerCase();

function filtered(rows) {
  const state = processFilter();
  const query = processQuery();
  const favorites = new Set(stored(FAVORITES_STORAGE, []));
  return (rows || []).filter((row) => {
    const matchesState = state === 'ALL'
      || (state === 'ATTENTION' ? row.state === 'WARNING' || row.state === 'ERROR'
        : state === 'FAVORITES' ? favorites.has(row.processId) : row.state === state);
    const matchesQuery = !query || row.name.toLowerCase().includes(query)
      || row.processId?.toLowerCase().includes(query);
    return matchesState && matchesQuery;
  }).sort((left, right) => favoriteFirst(left, right) || severityFirst(left, right));
}

function favoriteFirst(left, right) {
  const favorites = new Set(stored(FAVORITES_STORAGE, []));
  return Number(favorites.has(right.processId)) - Number(favorites.has(left.processId));
}

const SEVERITY = { ERROR: 0, WARNING: 1, UNKNOWN: 2, OK: 3 };

/** Le plus grave d'abord, puis le plus critique déclaré. Le tri est stable : à égalité, l'ordre déclaré reste. */
const severityFirst = (left, right) => (SEVERITY[left.state] ?? 2) - (SEVERITY[right.state] ?? 2)
  || criticalityRank(businessOf(left.processId)) - criticalityRank(businessOf(right.processId));

// La synthèse n'affiche que huit lignes : triée par les seuls favoris, elle pouvait taire un processus en erreur.
const prioritized = (rows) => [...(rows || [])].sort((left, right) => severityFirst(left, right) || favoriteFirst(left, right));

export function processShortcuts() {
  const views = stored(SAVED_VIEWS_STORAGE, []).map((view, index) => ({
    type: 'view',
    label: view.name,
    href: `#/processes?${new URLSearchParams({
      ...(view.state && view.state !== 'ALL' ? { etat: view.state } : {}),
      ...(view.query ? { q: view.query } : {}),
    }).toString()}`.replace(/\?$/, ''),
    keywords: `${view.state || 'ALL'} ${view.query || ''}`,
    index,
  }));
  const favorites = new Set(stored(FAVORITES_STORAGE, []));
  const rows = current()?.processes || [];
  const favoriteItems = rows.filter((row) => favorites.has(row.processId)).map((row) => ({
    type: 'favorite',
    label: row.name,
    href: `#/processes?processus=${encodeURIComponent(row.processId)}`,
    keywords: `${row.processId} ${row.state || ''}`,
  }));
  return [...views, ...favoriteItems];
}

/** Colonnes de la vue d'ensemble : l'essentiel d'abord, le relevé technique au second niveau. */
const COMPACT = ['Processus', 'État', 'État par cycle', 'Retard', 'Couverture'];
/** Le demi-panneau de la vue d'ensemble n'a pas la place des vingt cycles de la vue complète. */
const COMPACT_CYCLES = 14;
const FULL = ['Processus', 'État', 'État par cycle', 'Retard', 'Durée', 'Exécution', 'Couverture', 'Relevé'];

function processTable(rows, onSelect, limit, columns = FULL) {
  if (!rows || !rows.length) {
    if (current()?.processes?.length) return empty('Aucun processus dans cette sélection.',
      'Élargissez vos filtres ou affichez tous les processus surveillés.',
      { onClick: () => {
        remember(PROCESS_FILTER_STORAGE, { state: 'ALL', query: '' });
        setOperatorContext({ process: '', period: 'all' });
        $('#context-process').value = '';
        $('#context-period').value = 'all';
        if (params().has('q') || params().has('etat')) setParams({ q: null, etat: null });
        syncFilters();
        location.hash = '#/processes';
        processes();
      }, label: 'Afficher tous les processus' });
    const guide = empty('Votre premier processus commence ici.',
      'Renseignez son nom et son topic d’entrée. Vous pourrez vérifier sa déclaration avant l’enregistrement.',
      { href: '#/chat?creation=process', label: 'Préparer un processus' });
    guide.classList.add('empty-guide');
    const steps = el('ol', 'empty-steps');
    ['Décrire le processus', 'Choisir les topics à suivre', 'Vérifier la déclaration']
      .forEach((label) => steps.append(el('li', null, label)));
    guide.querySelector('.empty-action').before(steps);
    return guide;
  }
  const table = el('table', 'grid');
  const head = el('thead');
  const headRow = el('tr');
  // Sans historique lisible, une colonne de tirets n'apprendrait rien : elle disparaît.
  columns = columns.filter((label) => history || label !== 'État par cycle');
  const shown = limit ? COMPACT_CYCLES : Infinity;
  const cellsOf = (row) => processCells(history, row.processId).slice(-shown);
  columns.forEach((label) => {
    const header = el('th', null, label);
    if (label === 'État par cycle') header.dataset.sort = 'none';
    headRow.append(header);
  });
  head.append(headRow);
  table.append(head);

  const cells = {
    Processus: (row) => el('td', 'strong', row.name),
    État: (row) => {
      const cell = el('td');
      cell.append(stateTag(row.state));
      return cell;
    },
    'État par cycle': (row) => {
      const cell = el('td');
      cell.append(stateStrip(cellsOf(row)));
      return cell;
    },
    Exécution: (row) => sortKey(el('td', null, clockTime(row.lastRun)), row.lastRun),
    Durée: (row) => sortKey(el('td', null, duration(row.durationMillis)), row.durationMillis),
    // Un retard toléré n'est pas une alerte : la couleur suit l'état du processus, pas le seul chiffre.
    Retard: (row) => {
      const cell = el('td', row.delayMillis && ['WARNING', 'ERROR'].includes(row.state) ? 'warn' : null, limit ? duration(row.delayMillis) : null);
      if (!limit) {
        const line = el('div', 'delay-trend');
        line.append(el('span', null, duration(row.delayMillis)));
        const curve = sparkline(cellsOf(row).map((item) => item.delayMillis), { width: 90, height: 18, format: duration });
        if (curve) line.append(curve);
        cell.append(line);
      }
      return sortKey(cell, row.delayMillis);
    },
    Couverture: (row) => {
      const cell = el('td');
      cell.append(coverageTag(row.coverage));
      return cell;
    },
    Relevé: (row) => el('td', 'muted', row.note || '—'),
  };

  const body = el('tbody');
  const previousProcesses = new Map((cycleBaseline(current())?.processes || [])
    .map((item) => [item.processId, item]));
  for (const row of (limit ? rows.slice(0, limit) : rows)) {
    const line = el('tr');
    columns.forEach((column) => line.append(cells[column](row)));
    const before = previousProcesses.get(row.processId);
    if (before && before.state !== row.state) {
      line.dataset.stateChange = row.state;
      if (animateCycleChanges) line.classList.add('just-changed');
      const name = line.querySelector('td');
      name.append(el('span', 'process-change-label', ` ${before.state} → ${row.state}`));
    }
    if (onSelect) {
      line.tabIndex = 0;
      line.classList.add('clickable');
      line.addEventListener('click', () => onSelect(row));
      line.addEventListener('keydown', (event) => {
        if (event.key === 'Enter') onSelect(row);
      });
    }
    body.append(line);
  }
  table.append(body);

  const scroll = el('div', 'scroll-x');
  scroll.append(sortable(table));
  return history ? frag(scroll, stripLegend(Math.min(history.cycles.length, shown))) : scroll;
}

/**
 * Une clé de tri brute quand l'affiché ne se trie pas : « il y a 4 min » ou « 14:32 » rangés par
 * ordre alphabétique donneraient un ordre qui a l'air juste, ce qui est pire que pas de tri.
 */
function sortKey(cell, value) {
  if (value !== null && value !== undefined) cell.dataset.sort = String(value);
  return cell;
}

/**
 * Un relevé partiel se voit dans le tableau, pas seulement dans le détail : c'est là que naissent
 * les conclusions fausses, et une case vide ne les signale pas.
 */
function coverageTag(coverage) {
  if (!coverage) return el('span', 'muted', '—');
  if (coverage.complete) return stateTag('OK', 'Complète');
  if (coverage.stopReason === 'NOT_REPORTED') {
    const tag = stateTag('UNKNOWN', 'Non rendue');
    tag.title = 'Aucun outil n’a rendu d’enveloppe de couverture : ni complète, ni déclarée incomplète.';
    return tag;
  }
  const tag = stateTag('WARNING', 'Partielle');
  tag.title = coverageReason(coverage);
  return tag;
}

function coverageReason(coverage) {
  const reason = stopReasonLabel(coverage.stopReason);
  const missed = coverage.notReached?.length
    ? ` — non lu : ${coverage.notReached.join(', ')}`
    : '';
  return `${reason}${coverage.detail ? ` (${coverage.detail})` : ''}${missed}`;
}

/**
 * Les liens déclarés avec le processus (topic dans Argos Explorer, carte…), lus une fois : ils
 * viennent de la configuration et ne changent pas d'un sondage à l'autre. Une lecture en échec ne
 * cache rien d'autre du panneau, elle n'affiche simplement pas de lien.
 */
let declaredProcesses = null;
function processLinks(processId) {
  declaredProcesses ??= api(`${BASE}/processes/definitions`).catch(() => { declaredProcesses = null; return []; });
  return declaredProcesses.then((rows) => (rows || []).find((process) => process.id === processId)?.links || []);
}

function openProcess(row) {
  const data = current();
  const alerts = (data?.alerts || []).filter((alert) => alert.processId === row.processId);
  const maintenance = (data?.maintenance || []).find((window) => window.processId === row.processId);
  const body = frag(
    definition('État', stateTag(row.state)),
    definition('Dernière exécution', el('span', null, stamp(row.lastRun))),
    definition('Fraîcheur', freshnessTag(row.lastRun, 'Mesuré')),
    definition('Durée', el('span', null, duration(row.durationMillis))),
    definition('Retard', el('span', null, duration(row.delayMillis))),
    definition('Relevé', el('span', null, row.note || '—')),
    definition('Couverture', coverageTag(row.coverage)),
  );
  const extra = el('div');
  const actions = el('div', 'context-actions context-actions-standard');
  const favorites = new Set(stored(FAVORITES_STORAGE, []));
  const favorite = el('button', 'ghost', favorites.has(row.processId) ? '★ Retirer des favoris' : '☆ Ajouter aux favoris');
  favorite.type = 'button';
  favorite.addEventListener('click', () => {
    if (favorites.has(row.processId)) favorites.delete(row.processId); else favorites.add(row.processId);
    remember(FAVORITES_STORAGE, [...favorites]);
    favorite.textContent = favorites.has(row.processId) ? '★ Retirer des favoris' : '☆ Ajouter aux favoris';
    toast(favorites.has(row.processId) ? `${row.name} ajouté aux favoris.` : `${row.name} retiré des favoris.`);
    if (!$('#view-processes').hidden) processes();
  });
  const standard = contextualActionBar({
    title: `Processus · ${row.name}`,
    context: processContext(row, alerts),
    contextId: `process:${row.processId}`,
    auditQuery: row.processId,
  });
  actions.append(favorite, ...standard.children);
  extra.append(actions);
  const links = el('div', 'process-links');
  extra.append(links);
  processLinks(row.processId).then((declared) => {
    if (!declared.length) return;
    links.append(el('span', 'muted', 'Voir aussi'));
    declared.forEach((link) => {
      const anchor = el('a', 'ghost', `${link.label} ↗`);
      anchor.href = link.url;
      anchor.target = '_blank';
      anchor.rel = 'noopener noreferrer';
      links.append(anchor);
    });
  });
  if (row.coverage && !row.coverage.complete && row.coverage.stopReason !== 'NOT_REPORTED') {
    const banner = el('p', 'banner',
      `Relevé partiel : ${coverageReason(row.coverage)}. Une passe incomplète peut prouver une `
      + 'présence, jamais une absence — l’état est donc inconnu, pas sain.');
    extra.append(banner);
  }

  const forecastHost = el('section', 'process-forecasts');
  extra.append(forecastHost);
  processForecasts(row.processId, forecastHost);

  extra.append(el('h3', 'drawer-sub', 'Tendance'));
  const trend = el('div');
  trend.append(el('p', 'muted', 'Chargement…'));
  extra.append(trend);
  loadProcessTrend(row.processId, trend);

  extra.append(el('h3', 'drawer-sub', 'Maintenance'));
  extra.append(maintenanceControls(row, maintenance));

  if (alerts.length) {
    extra.append(el('h3', 'drawer-sub', 'Alertes actives'));
    alerts.forEach((alert) => extra.append(alertCard(alert)));
  } else {
    extra.append(empty('Aucune alerte sur ce processus.'));
  }
  setParams({ processus: row.processId, alerte: null, decision: null, episode: null }, true);
  openDrawer(row.name, frag(body, extra));
}

/** Un point par cycle qui a relevé ce processus précis — voir SupervisionService.processHistory. */
async function loadProcessTrend(processId, host) {
  try {
    const points = await api(`${BASE}/processes/${encodeURIComponent(processId)}/history`);
    const chronological = [...points].reverse();
    const graphic = sparkline(chronological.map((point) => point.delayMillis), { format: duration });
    host.replaceChildren(graphic
      ? frag(el('span', 'muted', `Retard sur les ${chronological.length} derniers relevés · `), graphic)
      : empty('Pas encore de tendance.', 'Il faut au moins deux relevés pour en tracer une.'));
  } catch (error) {
    host.replaceChildren(errorState(error));
  }
}

/**
 * Un déploiement connu ne doit pas se lire comme un incident : pendant la fenêtre, ce processus ne
 * produit ni alerte ni décision, même en anomalie réelle — son état relevé reste affiché tel quel.
 */
function maintenanceControls(row, maintenance) {
  const wrap = el('div');
  if (maintenance) {
    wrap.append(el('p', null, `En maintenance jusqu’à ${stamp(maintenance.until)}`
      + (maintenance.reason ? ` — ${maintenance.reason}` : '')));
    const end = el('button', 'ghost', 'Lever la maintenance');
    end.type = 'button';
    end.addEventListener('click', () => busy(end, async () => {
      try {
        await api(`${BASE}/processes/${encodeURIComponent(row.processId)}/maintenance`, { method: 'DELETE' });
        toast('Maintenance levée');
        dismissDrawer();
        await refresh();
      } catch (error) {
        report(error);
      }
    }));
    wrap.append(end);
    return wrap;
  }
  wrap.append(el('p', 'hint', 'Pendant une fenêtre de maintenance, ce processus ne produit ni '
    + 'alerte ni décision — son état réel reste affiché.'));
  const declare = el('button', 'ghost', 'Mettre en maintenance (2 h)');
  declare.type = 'button';
  declare.addEventListener('click', () => busy(declare, async () => {
    try {
      await api(`${BASE}/processes/${encodeURIComponent(row.processId)}/maintenance`,
        { method: 'POST', body: { duration: 'PT2H', reason: 'Déclarée depuis la console' } });
      toast('Maintenance déclarée pour 2 h', undefined, {
        label: 'Annuler',
        run: async () => {
          await api(`${BASE}/processes/${encodeURIComponent(row.processId)}/maintenance`, { method: 'DELETE' });
          toast('Maintenance annulée.');
          await refresh();
        },
      });
      dismissDrawer();
      await refresh();
    } catch (error) {
      report(error);
    }
  }));
  wrap.append(declare);
  return wrap;
}

/* ── Anomalies et décisions ────────────────────────────────────────────── */

function alertCard(alert) {
  const card = el('article', 'card');
  card.dataset.state = alert.severity;
  const head = el('header');
  head.append(el('h3', null, alert.title));
  head.append(stateTag(alert.severity));
  card.append(head);
  card.append(el('p', 'muted', alert.processName));
  const business = businessLine(alert.processId);
  if (business) card.append(business);
  card.append(recurrence(alert));
  const followed = followUpLine(alert.handling);
  if (followed) card.append(followed);
  card.append(confidenceBar(alert.confidence, alert.observations?.length));
  const open = el('button', 'ghost', 'Examiner');
  open.type = 'button';
  // Répété une fois par carte : sans libellé, un lecteur d'écran n'entend qu'« Examiner ».
  open.setAttribute('aria-label', `Examiner : ${alert.title}`);
  open.addEventListener('click', () => openAnomaly(alert));
  const actions = el('div', 'card-actions');
  const ask = contextChatButton('Demander à l’agent', `Alerte · ${alert.title}`,
    alertContext(alert), `alert:${alert.id}`);
  actions.append(open, ask);
  const take = takeAlertButton(alert);
  if (take) actions.append(take);
  card.append(actions);
  return card;
}

function contextualActionBar({ title, context, contextId, auditQuery, primaryLabel = 'Interroger l’agent' }) {
  const actions = el('div', 'context-actions context-actions-standard');
  actions.append(contextChatButton(primaryLabel, title, context, contextId, 'primary'));
  const audit = el('button', 'ghost', 'Voir l’audit');
  audit.type = 'button';
  audit.addEventListener('click', () => {
    dismissDrawer();
    location.hash = `#/audit?q=${encodeURIComponent(auditQuery || title)}`;
  });
  const copy = el('button', 'ghost', 'Copier le lien');
  copy.type = 'button';
  copy.addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(location.href); toast('Lien copié'); }
    catch { toast('Copie indisponible dans ce navigateur', 'error'); }
  });
  actions.append(audit, copy);
  return actions;
}

function contextChatButton(label, title, context, contextId, className = 'ghost') {
  const ask = el('button', className, label);
  ask.type = 'button';
  ask.addEventListener('click', () => {
    // Un détail ouvert est modal ; le fermer évite de laisser une seconde couche marquée modale
    // derrière le chat, qui lui reste volontairement non modal à côté du cockpit.
    if (drawerOpen()) dismissDrawer();
    dispatchEvent(new CustomEvent('kex:context-chat', { detail: { title, context, contextId } }));
  });
  return ask;
}
const alertContext = (alert) => [
  `Analyse l’alerte « ${alert.title} » sur ${alert.processName} (${alert.processId}).`,
  seenLine(alert),
  `Gravité : ${alert.severity}. Confiance : ${percent(alert.confidence)}. Occurrences : ${alert.occurrences || 1}.`,
  alert.analysis && `Analyse actuelle : ${alert.analysis}`,
  alert.probableCause && `Cause probable : ${alert.probableCause}`,
  alert.recommendation && `Recommandation actuelle : ${alert.recommendation}`,
  measuresLine(alert),
  followUpContext(alert.handling),
  'Explique le diagnostic, les risques et les prochaines étapes prioritaires.',
].filter(Boolean).join('\n');

const processContext = (row, alerts) => [
  `Analyse le processus « ${row.name} » (${row.processId}).`,
  `État : ${row.state}. Dernière exécution : ${stamp(row.lastRun)}. Retard : ${duration(row.delayMillis)}.`,
  row.note && `Dernier relevé : ${row.note}`,
  alerts.length && `Alertes actives : ${alerts.map((item) => item.title).join(', ')}.`,
  'Explique la situation, son évolution probable et les actions recommandées.',
].filter(Boolean).join('\n');

/** Un symptôme qui revient n'est pas un incident de plus : c'est le même, qui dure. */
function recurrence(alert) {
  if (!alert.occurrences || alert.occurrences < 2) {
    return el('p', 'hint', `Premier relevé ${ago(alert.lastSeenAt)}`);
  }
  return el('p', 'hint',
    `${alert.occurrences} relevés depuis ${clockTime(alert.firstSeenAt)} — dernier ${ago(alert.lastSeenAt)}`);
}

function openAnomaly(anomaly) {
  const body = el('div');
  // Le titre est déjà celui du panneau : la pastille n'y ajoute que la gravité, en français.
  body.append(stateTag(anomaly.severity));
  body.append(el('p', 'muted', anomaly.processName));
  body.append(contextualActionBar({
    title: `Alerte · ${anomaly.title}`,
    context: alertContext(anomaly),
    contextId: `alert:${anomaly.id}`,
    auditQuery: anomaly.processId || anomaly.id,
  }));
  if (anomaly.occurrences) body.append(recurrence(anomaly));
  if (anomaly.handling) {
    body.append(el('h3', 'drawer-sub', 'Suivi'), followUpPanel(anomaly.handling.episodeId, redrawAlerts));
  }

  body.append(el('h3', 'drawer-sub', 'Ce que l’agent observe'));
  if (anomaly.observations?.length) {
    const list = el('ul', 'observations');
    anomaly.observations.forEach((observation) => {
      const item = el('li');
      item.append(el('span', 'label', observation.label), el('span', 'value', observation.value));
      list.append(item);
    });
    body.append(list);
  } else {
    body.append(empty('Aucune mesure rendue.'));
  }

  body.append(el('h3', 'drawer-sub', 'Analyse'));
  body.append(el('p', 'evidence-text', anomaly.analysis || 'Aucune analyse fournie.'));
  if (anomaly.probableCause) {
    body.append(el('p', 'muted evidence-text', `Cause probable : ${anomaly.probableCause}`));
  }
  if (anomaly.knowledgeReference) {
    // Rapporté tel quel : le modèle cite, rien ici ne vérifie ni ne retrouve la note elle-même.
    body.append(el('p', 'muted', `Connaissance mobilisée : ${anomaly.knowledgeReference}`));
  }

  body.append(el('h3', 'drawer-sub', 'Confiance'));
  body.append(confidenceBar(anomaly.confidence, anomaly.observations?.length));

  if (anomaly.recommendation) {
    body.append(el('h3', 'drawer-sub', 'Action recommandée'));
    body.append(el('p', null, anomaly.recommendation));
  }

  const decision = (current()?.pending || []).find((item) => item.id === anomaly.pendingDecisionId);
  if (decision) body.append(approvalCard(decision));

  if (anomaly.id) setParams({ alerte: anomaly.id, processus: null, decision: null, episode: null }, true);
  openDrawer(anomaly.title, body);
  linkEvidence(body);
}

/** La fiche d'une alerte qui n'est plus active : ses dernières mesures et son suivi. */
async function openEpisode(id) {
  setParams({ episode: id, alerte: null, processus: null, decision: null }, true);
  openDrawer('Alerte', loading());
  try {
    const episode = await api(`${BASE}/alerts/episodes/${encodeURIComponent(id)}`);
    const body = el('div');
    body.append(statusTag(episode), el('p', 'muted',
      `${episode.processName} · ouverte ${stamp(episode.openedAt)}, ${episode.occurrences} relevé(s), dernier ${stamp(episode.lastSeenAt)}`));
    body.append(el('h3', 'drawer-sub', 'Dernières mesures'));
    if (episode.observations.length) {
      const list = el('ul', 'observations');
      episode.observations.forEach((observation) => {
        const item = el('li');
        item.append(el('span', 'label', observation.label), el('span', 'value', observation.value));
        list.append(item);
      });
      body.append(list);
    } else {
      body.append(empty('Aucune mesure rendue.'));
    }
    body.append(el('h3', 'drawer-sub', 'Suivi'), followUpPanel(id, redrawAlerts));
    openDrawer(episode.title, body);
    linkEvidence(body);
  } catch (error) {
    openDrawer('Alerte', errorState(error, () => openEpisode(id)));
  }
}

/** Une jauge ne s'affiche jamais seule : ce qui la fonde l'accompagne toujours. */
function rateBar(label, ratio, footnote) {
  const wrap = el('div', 'confidence');
  const bar = el('div', 'bar');
  const fill = el('span');
  fill.style.width = `${Math.round((ratio ?? 0) * 100)}%`;
  bar.append(fill);
  wrap.append(el('span', 'label', `${label} ${percent(ratio)}`), bar);
  wrap.append(el('span', 'hint', footnote));
  return wrap;
}

/**
 * La confiance ne s'affiche jamais seule : le nombre d'observations qui la fondent l'accompagne,
 * parce qu'un pourcentage rendu par un modèle n'est pas une probabilité mesurée.
 */
function confidenceBar(confidence, observations) {
  return rateBar('Confiance', confidence, observations
    ? `Fondée sur ${observations} observation${observations > 1 ? 's' : ''}`
    : 'Aucune observation à l’appui');
}

/**
 * Ce qui partira vers l'outil, lisible sans JSON : là où un humain approuve, il doit voir la cible
 * exacte de l'action, puisque c'est elle — et non le libellé du modèle — qui atteint l'outil.
 */
function actionParameters(decision) {
  const entries = Object.entries(decision.actionArguments || {});
  if (!entries.length) return null;
  const list = el('dl', 'action-parameters');
  for (const [key, value] of entries) {
    list.append(el('dt', null, key), el('dd', 'mono', typeof value === 'string' ? value : JSON.stringify(value)));
  }
  return list;
}

/**
 * Ce qu'une simulation préalable a rendu : la cible complète (arguments fixes de la liaison compris)
 * et ce que l'outil dit qu'il ferait. C'est cela que l'humain approuve, pas le libellé du modèle.
 */
function simulationParameters(decision) {
  const simulation = decision.simulation;
  if (!simulation) return null;
  const list = el('dl', 'action-parameters');
  const entries = [...Object.entries(simulation.shown || {}), ...Object.entries(simulation.arguments || {})];
  for (const [key, value] of entries) {
    list.append(el('dt', null, key), el('dd', 'mono', typeof value === 'string' ? value : JSON.stringify(value)));
  }
  return list;
}

/**
 * L'appel exact qu'enverrait l'approbation, lu au serveur (le même calcul que l'exécution) : les
 * arguments que la liaison fixe l'emportent sur ceux du modèle, et la carte ne montrait que les
 * seconds. Chaque argument dit son origine ; ce qu'engage un outil connu (dépôt, commit non figé,
 * compilation) est dit en clair. Si l'appel ne se lit pas, on retombe sur les arguments proposés,
 * en le disant.
 */
function plannedCallBlock(decision) {
  const wrap = el('div', 'planned-call');
  wrap.dataset.state = 'loading';
  const proposedOnly = (sentence) => {
    wrap.append(el('p', 'hint', sentence));
    const proposed = actionParameters(decision);
    if (proposed) wrap.append(proposed);
  };
  api(`${BASE}/decisions/${encodeURIComponent(decision.id)}/call`).then((call) => {
    if (!call) {
      wrap.dataset.state = 'unbound';
      proposedOnly('Aucun outil MCP lié à cette capacité : l’approbation n’enverra aucun appel d’outil.');
      return;
    }
    wrap.dataset.state = 'ready';
    wrap.append(el('p', 'planned-call-tool mono', `${call.tool} sur ${call.connection}`
      + (call.governedOnly ? ' — outil réservé aux actions approuvées' : '')));
    if (call.highlights?.length) {
      const lines = el('dl', 'action-parameters planned-call-highlights');
      for (const line of call.highlights) {
        const value = el('dd', line.warning ? 'warn' : null, line.value);
        lines.append(el('dt', null, line.label), value);
      }
      wrap.append(lines);
    }
    const list = el('dl', 'action-parameters');
    for (const argument of call.arguments || []) {
      const value = el('dd', 'mono', typeof argument.value === 'string' ? argument.value : JSON.stringify(argument.value));
      value.append(el('span', 'hint planned-call-origin', ` · ${argument.origin}`));
      list.append(el('dt', null, argument.name), value);
    }
    wrap.append(list);
  }).catch(() => {
    wrap.dataset.state = 'unread';
    proposedOnly('Appel exact non lu : seuls les arguments proposés par le modèle sont affichés.');
  });
  return wrap;
}

function approvalCard(decision) {
  const card = el('article', 'card approval');
  card.append(el('h3', null, 'Action requise'));
  card.append(el('p', 'strong', decision.action));
  // L'échéance pèse sur la décision : approuver à 9 h 58 pour une échéance de 10 h n'est pas
  // le même choix qu'à 7 h.
  const business = businessLine(decision.processId);
  if (business) card.append(business);
  card.append(definition('Pourquoi', el('span', null, decision.context || decision.objective || '—')));
  card.append(definition('Impact estimé', el('span', null, decision.estimatedImpact || '—')));
  card.append(definition('Appel exact', plannedCallBlock(decision)));
  const simulation = simulationParameters(decision);
  if (simulation) card.append(definition('Simulation (rien écrit)', simulation));
  card.append(confidenceBar(decision.confidence, decision.observations?.length));
  card.append(decisionActions(decision));
  return card;
}

/** Le niveau de la capacité d'une décision : {@code undefined} tant que l'échelle n'a pas été lue. */
function riskOfDecision(decision) {
  if (!risks) return undefined;
  return risks[decision.capability] ?? null;
}

function riskLine(decision) {
  const level = riskOfDecision(decision);
  const line = el('p', 'decision-risk');
  line.append(el('span', 'label', 'Niveau de risque '));
  if (level === undefined) {
    const unread = el('span', 'risk-tag', 'Niveau non lu');
    unread.dataset.risk = 'none';
    line.append(unread);
  } else line.append(riskTag(level));
  if (level === 'N3') line.append(el('span', 'hint', ' Interdite à l’agent : approuvée, elle sera bloquée et devra se mener hors agent.'));
  else if (level === 'N2') line.append(el('span', 'hint', ' Validation humaine et plan de retour arrière requis.'));
  return line;
}

function decisionActions(decision) {
  const wrap = el('div', 'decision-actions');
  wrap.append(riskLine(decision));
  if (decision.expiresAt) {
    wrap.append(el('p', 'hint', `La demande expire ${ago(decision.expiresAt)}`));
  }
  const actions = el('div', 'row-end');
  const reject = el('button', 'ghost danger', 'Refuser');
  reject.type = 'button';
  reject.setAttribute('aria-label', `Refuser : ${decision.action}`);
  reject.addEventListener('click', () => busy(reject, () => resolveDecision(decision, false)));
  const approve = el('button', 'primary', 'Approuver');
  approve.type = 'button';
  approve.setAttribute('aria-label', `Approuver : ${decision.action}`);
  approve.addEventListener('click', () => busy(approve, () => resolveDecision(decision, true)));
  actions.append(reject, approve);
  wrap.append(actions);
  return wrap;
}

async function resolveDecision(decision, approve) {
  const confirmed = await confirmAction({
    title: approve ? 'Confirmer cette action' : 'Confirmer le refus',
    accept: approve ? `Confirmer : ${decision.action}` : `Refuser : ${decision.action}`,
    lines: [
      ['Action', decision.action],
      ['Processus', decision.processName],
      ['Pourquoi', decision.context || decision.objective || '—'],
      ['Impact estimé', decision.estimatedImpact || '—'],
      ['Confiance', percent(decision.confidence)],
      ['Niveau de risque', riskOfDecision(decision) === undefined ? 'non lu' : riskLabel(riskOfDecision(decision))],
      ['Conséquence', approve
        ? (riskOfDecision(decision) === 'N3'
          ? 'Niveau N3 : le serveur bloquera l’exécution ; l’action se mène hors agent.'
          : 'L’action part immédiatement vers l’outil MCP lié à la capacité.')
        : 'Aucune action ne sera exécutée ; le refus est conservé dans l’audit.'],
    ],
  });
  if (!confirmed) return;

  try {
    const before = approve ? actionBaseline(decision) : null;
    const body = approve ? undefined : { reason: 'Refusée depuis la console' };
    const result = await api(`${BASE}/decisions/${encodeURIComponent(decision.id)}/${approve ? 'approve' : 'reject'}`,
      { method: 'POST', body });
    toast(`${decision.action} — ${DECISION_LABELS[result.status] || result.status}`,
      ['FAILED', 'VERIFICATION_FAILED'].includes(result.status) ? 'error' : undefined);
    if (approve && ['EXECUTED', 'EXECUTED_UNVERIFIED', 'VERIFIED', 'VERIFICATION_FAILED', 'VERIFICATION_UNKNOWN'].includes(result.status) && before) {
      remember('kex.agent.action-verification', {
        decisionId: decision.id,
        processId: decision.processId,
        processName: decision.processName,
        action: decision.action,
        executedAt: new Date().toISOString(),
        before,
      });
    }
    // Le paramètre part avec le panneau : sinon un rechargement rouvrirait une décision tranchée.
    dismissDrawer();
    await overview();
    if (!$('#view-decisions').hidden) await decisions();
  } catch (error) {
    report(error);
  }
}

function actionBaseline(decision) {
  const data = current();
  const process = (data?.processes || []).find((row) => row.processId === decision.processId);
  const alerts = (data?.alerts || []).filter((alert) => alert.processId === decision.processId);
  return {
    cycleAt: data?.agent?.lastCycleAt || null,
    state: process?.state || 'UNKNOWN',
    delayMillis: process?.delayMillis ?? null,
    alertIds: alerts.map((alert) => alert.id),
    alertCount: alerts.length,
  };
}

export async function decisions() {
  const context = operatorContext();
  await render($('#decisions-list'), () => withSnapshot(api(`${BASE}/decisions`)), (rows) => {
    const state = params().get('decisionEtat') || stored(DECISION_FILTER_STORAGE, 'ALL');
    const scoped = rows.filter((decision) =>
      matchesOperatorProcess(decision, context) && inOperatorPeriod(operatorTimestamp(decision), context));
    const matching = scoped.filter((decision) => state === 'ALL'
      || (state === 'PENDING' && decision.status === 'PENDING_APPROVAL')
      || (state === 'FAILED' && ['FAILED', 'EXPIRED'].includes(decision.status))
      || (state === 'RESOLVED' && ['EXECUTED', 'EXECUTED_UNVERIFIED', 'VERIFIED', 'VERIFICATION_FAILED', 'VERIFICATION_UNKNOWN', 'REJECTED', 'BLOCKED', 'SIMULATED'].includes(decision.status)));
    if (!scoped.length) return emptyView({ data: current(), noun: 'Aucune décision', reload: decisions,
      idle: ['Aucune décision pour l’instant.', 'L’agent n’a rien proposé : les processus analysés n’en demandaient pas.'] });
    if (!matching.length) return empty('Aucune décision dans cette vue.', 'Choisissez un autre filtre.');
    const list = el('div', 'decision-rows');
    matching.forEach((decision) => list.append(decisionRow(decision)));
    return list;
  });
  // Un rendu neuf n'a aucune case cochée : la barre doit redevenir cachée avec lui, pas rester
  // affichée pour une sélection qui n'existe plus dans le DOM qui vient de la remplacer.
  updateBulkBar();
}

function decisionRow(decision) {
  const card = el('article', 'card decision-card');
  card.dataset.state = DECISION_STATES[decision.status] || 'UNKNOWN';
  const head = el('header');
  // Seule une décision encore en attente se sélectionne : les autres sont déjà tranchées, cocher
  // une décision exécutée ou refusée n'aurait rien à faire dans une action groupée.
  if (decision.status === 'PENDING_APPROVAL') {
    const checkbox = el('input');
    checkbox.type = 'checkbox';
    checkbox.className = 'bulk-select';
    checkbox.dataset.decisionId = decision.id;
    checkbox.setAttribute('aria-label', `Sélectionner : ${decision.action}`);
    checkbox.addEventListener('change', updateBulkBar);
    head.append(checkbox);
  }
  head.append(el('span', 'time', clockTime(decision.decidedAt)));
  head.append(el('h3', null, decision.objective || decision.action));
  head.append(stateTag(DECISION_STATES[decision.status], DECISION_LABELS[decision.status] || decision.status));
  card.append(head);
  const meta = el('div', 'decision-meta');
  meta.append(el('span', null, decision.processName));
  meta.append(el('span', null, CAPABILITIES[decision.capability] || decision.capability));
  meta.append(el('span', null, `Confiance ${percent(decision.confidence)}`));
  card.append(meta);
  // La ligne dit quoi et où ; diagnostic, impact et appel exact se lisent dans le panneau, avant de trancher.
  const proposal = el('p', 'decision-proposal');
  proposal.append(el('span', 'label', 'Action proposée '), decision.action);
  card.append(proposal);
  const open = el('button', 'ghost', 'Comprendre la décision');
  open.type = 'button';
  open.setAttribute('aria-label', `Comprendre la décision : ${decision.action}`);
  open.addEventListener('click', () => openDecision(decision.id));
  card.append(open);
  return card;
}

function updateBulkBar() {
  const boxes = [...document.querySelectorAll('#decisions-list .bulk-select:checked')];
  const bar = $('#decisions-bulk-bar');
  bar.hidden = boxes.length === 0;
  $('#decisions-bulk-count').textContent = boxes.length
    ? `${boxes.length} décision${boxes.length > 1 ? 's' : ''} sélectionnée${boxes.length > 1 ? 's' : ''}`
    : '';
}

/**
 * Une boucle d'appels au chemin déjà existant, pas un nouvel endpoint de lot : chaque décision
 * reste individuellement auditée et gardée par son propre verrou d'état côté serveur — une
 * approbation groupée n'a besoin de rien de plus que ce que `resolveDecision` fait déjà une à une.
 */
async function bulkResolve(approve) {
  const ids = [...document.querySelectorAll('#decisions-list .bulk-select:checked')]
    .map((box) => box.dataset.decisionId);
  if (!ids.length) return;

  const confirmed = await confirmAction({
    title: approve ? `Confirmer ${ids.length} approbation${ids.length > 1 ? 's' : ''}`
      : `Confirmer ${ids.length} refus`,
    accept: approve ? 'Confirmer les approbations' : 'Confirmer les refus',
    lines: [
      ['Décisions concernées', String(ids.length)],
      ['Conséquence', approve
        ? 'Chaque action part immédiatement vers l’outil MCP lié à sa capacité.'
        : 'Aucune action ne sera exécutée ; chaque refus est conservé dans l’audit.'],
    ],
  });
  if (!confirmed) return;

  const results = await Promise.allSettled(ids.map((id) => api(
    `${BASE}/decisions/${encodeURIComponent(id)}/${approve ? 'approve' : 'reject'}`,
    { method: 'POST', body: approve ? undefined : { reason: 'Refusée depuis la console (sélection groupée)' } })));
  const failed = results.filter((result) => result.status === 'rejected').length;
  toast(failed
    ? `${ids.length - failed}/${ids.length} décision(s) traitée(s), ${failed} en échec`
    : `${ids.length} décision(s) ${approve ? 'approuvée(s)' : 'refusée(s)'}`,
    failed ? 'error' : undefined);
  await overview();
  await decisions();
}

async function openDecision(id) {
  setParams({ decision: id, processus: null, alerte: null, episode: null }, true);
  openDrawer('Décision', loading());
  try {
    // Le niveau se lit avec la décision : ouverte par un lien, elle peut précéder le premier relevé.
    const [decision] = await Promise.all([api(`${BASE}/decisions/${encodeURIComponent(id)}`), loadRisks()]);
    const body = el('div', 'decision-detail');
    const hero = el('section', 'decision-hero');
    const meta = el('div', 'decision-meta');
    meta.append(stateTag(DECISION_STATES[decision.status], DECISION_LABELS[decision.status] || decision.status));
    meta.append(el('span', null, decision.processName));
    meta.append(el('span', null, stamp(decision.decidedAt)));
    hero.append(meta, el('h3', null, decision.objective || decision.action));
    if (decision.context) hero.append(el('p', null, decision.context));
    body.append(hero);
    body.append(contextualActionBar({
      title: `Décision · ${decision.action}`,
      context: [
        `Processus : ${decision.processName || '—'}`,
        `Objectif : ${decision.objective || '—'}`,
        `Action : ${decision.action}`,
        `Contexte : ${decision.context || '—'}`,
        `Impact : ${decision.estimatedImpact || '—'}`,
        `État : ${DECISION_LABELS[decision.status] || decision.status}`,
      ].join('\n'),
      contextId: `decision:${decision.id}`,
      auditQuery: decision.correlationId || decision.processName || decision.id,
    }));

    const evidence = decisionSection('Ce que l’agent a observé');
    if (decision.observations?.length) {
      const list = el('ul', 'observations');
      decision.observations.forEach((observation) => {
        const item = el('li');
        item.append(el('span', 'label', observation.label), el('span', 'value', observation.value));
        list.append(item);
      });
      evidence.append(list);
    } else {
      evidence.append(el('p', 'hint', 'Aucune mesure structurée n’accompagne cette décision.'));
    }
    body.append(evidence);

    const proposed = decisionSection('Action proposée');
    proposed.append(el('p', 'decision-action-text', decision.action));
    proposed.append(definition('Capacité', el('span', null,
      CAPABILITIES[decision.capability] || decision.capability)));
    proposed.append(definition('Appel exact', plannedCallBlock(decision)));
    body.append(proposed);

    const impact = decisionSection('Impact et risques');
    impact.append(el('p', null, decision.estimatedImpact || 'Aucun impact estimé n’a été fourni.'));
    impact.append(el('p', 'hint', 'Les risques spécifiques ne sont pas structurés séparément par '
      + 'le contrat actuel ; ils ne sont donc pas déduits par l’interface.'));
    body.append(impact);

    const confidence = decisionSection('Niveau de confiance');
    confidence.append(confidenceBar(decision.confidence, decision.observations?.length));
    body.append(confidence);

    if (decision.status === 'PENDING_APPROVAL') {
      const consequence = el('section', 'decision-consequence');
      consequence.append(el('strong', null, 'Conséquence de l’approbation'));
      consequence.append(el('p', null, `Dès votre approbation, l’agent exécute « ${decision.action} »`
        + `${decision.processName ? ` sur ${decision.processName}` : ''}, sans autre confirmation.`));
      consequence.append(decisionActions(decision));
      body.append(consequence);
    }

    if (decision.status !== 'PENDING_APPROVAL') {
      const result = decisionSection('Résultat');
      result.append(el('p', null, decision.result || 'Aucun détail fourni.'));
      if (decision.resolvedAt) result.append(el('p', 'hint', `Tranchée ${stamp(decision.resolvedAt)}`));
      body.append(result);
    }

    const technical = el('details', 'decision-technical technical-id');
    technical.append(el('summary', null, 'Données techniques'));
    const technicalBody = el('div');
    technicalBody.append(definition('Identifiant', el('code', null, decision.id)));
    technicalBody.append(definition('Politique', el('span', null, decision.policyVersion)));
    technicalBody.append(definition('Corrélation', el('code', null, decision.correlationId)));
    technicalBody.append(definition('Cycle', el('code', null, decision.cycleId)));
    technicalBody.append(definition('Capacité', el('code', null, decision.capability)));
    technical.append(technicalBody);
    body.append(technical);
    openDrawer(decision.action, body);
    linkEvidence(body);
  } catch (error) {
    openDrawer('Décision', errorState(error, () => openDecision(id)));
  }
}

function decisionSection(title) {
  const section = el('section', 'decision-section');
  section.append(el('h3', null, title));
  return section;
}

/* ── Alertes ───────────────────────────────────────────────────────────── */

export async function alerts() {
  await loadIdentity();
  await Promise.all([activeAlerts(), pastAlerts()]);
}

async function pastAlerts() {
  const context = operatorContext();
  await render($('#alerts-history'), () => api(`${BASE}/alerts/history`), (episodes) => {
    const shown = episodes.filter((item) =>
      // Une alerte non confirmée attend toujours quelqu'un : son âge ne la retire pas de l'écran.
      matchesOperatorProcess(item, context) && (isOpen(item) || inOperatorPeriod(item.statusAt, context)));
    return shown.length ? historyList(shown, openEpisode)
      : empty(episodes.length ? 'Aucune alerte passée dans ce contexte.' : 'Aucune alerte passée.');
  });
}

async function activeAlerts() {
  const context = operatorContext();
  await render($('#alerts-list'), () => withSnapshot(api(`${BASE}/alerts`)), (items) => {
    items = items.filter((item) =>
      matchesOperatorProcess(item, context) && inOperatorPeriod(operatorTimestamp(item), context));
    if (!items.length) {
      return emptyView({ data: current(), noun: 'Aucune alerte', reload: alerts,
        idle: ['Aucune alerte active.',
          'Une alerte que le dernier cycle ne revoit plus a cessé d’être vraie et sort de cette liste.',
          { href: '#/overview', label: 'Voir la synthèse' }] });
    }
    // Le serveur les rend déjà dédupliquées et triées — gravité, puis récurrence, puis fraîcheur.
    // Ne restent ici que le regroupement par processus et l'action à portée de clic.
    const groups = new Map();
    items.forEach((alert) => {
      const bucket = groups.get(alert.processId) || [];
      bucket.push(alert);
      groups.set(alert.processId, bucket);
    });
    const list = el('div', 'cards wide');
    for (const [, group] of groups) {
      const card = el('article', 'card');
      const worst = group.some((alert) => alert.severity === 'ERROR') ? 'ERROR' : 'WARNING';
      card.dataset.state = worst;
      const head = el('header');
      head.append(el('h3', null, group[0].processName));
      head.append(stateTag(worst, `${group.length} alerte${group.length > 1 ? 's' : ''}`));
      card.append(head);
      group.forEach((alert) => {
        const line = el('div', 'alert-line');
        const text = el('div', 'alert-text');
        text.append(el('strong', null, alert.title));
        text.append(el('span', 'muted', alert.recommendation || alert.analysis || ''));
        text.append(recurrence(alert));
        const followed = followUpLine(alert.handling);
        if (followed) text.append(followed);
        // Une alerte prise dans un regroupement du même cycle y renvoie : c'est là qu'elle se lit
        // avec les autres processus touchés en même temps.
        const group = groupOf(alert);
        if (group) {
          const link = el('a', 'correlated-link', `Regroupement corrélé · ${group.processCount} processus`);
          link.href = `#/incidents?incident=${encodeURIComponent(`cycle:${group.cycleId}`)}`;
          text.append(link);
        }
        line.append(text);
        const examine = el('button', 'ghost', 'Examiner');
        examine.type = 'button';
        examine.setAttribute('aria-label', `Examiner : ${alert.title}`);
        examine.addEventListener('click', () => openAnomaly(alert));
        line.append(examine);
        const take = takeAlertButton(alert);
        if (take) line.append(take);
        // Une alerte actionnable porte son action : la chercher ailleurs coûte un aller-retour.
        if (alert.pendingDecisionId) {
          const decide = el('button', 'primary', 'Décider');
          decide.type = 'button';
          decide.setAttribute('aria-label', `Décider : ${alert.title}`);
          decide.addEventListener('click', () => openDecision(alert.pendingDecisionId));
          line.append(decide);
        }
        card.append(line);
      });
      list.append(card);
    }
    return list;
  });
}

function groupOf(alert) {
  return (current()?.incidents || []).find((incident) => (incident.alertIds || []).includes(alert.id)) || null;
}

/* ── Audit ─────────────────────────────────────────────────────────────── */

export async function audit() {
  const query = (params().get('q') || '').toLowerCase();
  const context = operatorContext();
  await render($('#audit-table'), () => api(`${BASE}/audit`), (rows) => {
    const matching = rows.filter((row) =>
      matchesOperatorProcess(row, context)
      && inOperatorPeriod(row.at, context)
      && (!query || JSON.stringify(row).toLowerCase().includes(query)));
    // L'audit consigne aussi les gestes d'opérateur : il n'attend pas de cycle pour se remplir.
    if (!matching.length) return query ? empty('Aucune entrée ne correspond à la recherche.')
      : emptyView({ data: null, noun: 'Aucune entrée d’audit', reload: audit,
        idle: ['Aucune entrée d’audit.', 'Chaque décision et chaque changement y laisse une trace.'] });
    const table = el('table', 'grid');
    const head = el('thead');
    const headRow = el('tr');
    ['Horodatage', 'Acteur', 'Action', 'Processus', 'Motif', 'Politique', 'Résultat', 'Corrélation']
      .forEach((label) => headRow.append(el('th', null, label)));
    head.append(headRow);
    table.append(head);
    const body = el('tbody');
    matching.forEach((row) => {
      const line = el('tr');
      line.append(sortKey(el('td', null, stamp(row.at)), row.at));
      line.append(el('td', null, row.actor));
      line.append(el('td', 'strong', row.action));
      line.append(el('td', null, row.processId || '—'));
      line.append(el('td', 'muted', row.reason || '—'));
      line.append(el('td', null, row.policyVersion));
      line.append(el('td', null, row.result || '—'));
      line.append(el('td', 'mono muted', (row.correlationId || '').slice(0, 8)));
      body.append(line);
    });
    table.append(body);
    const scroll = el('div', 'scroll-x');
    scroll.append(sortable(table));
    return scroll;
  });
}

/* ── Activité opérationnelle ─────────────────────────────────────────── */

const ACTIVITY_SHOWN = 100;
const hourSlot = (at) => new Date(at).toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
const daySlot = (at) => new Date(at).toLocaleDateString('fr-FR', { day: '2-digit', month: '2-digit' });

/**
 * L'audit écrit « FAILED — motif » ou « Échec », jamais « FAILED » seul : comparé à l'identique,
 * chaque échec de l'agent s'affichait « OK » dans l'Activité.
 */
function auditOutcome(result) {
  const text = String(result || '');
  const status = text.split(' — ')[0];
  if (DECISION_STATES[status]) return { state: DECISION_STATES[status], label: DECISION_LABELS[status] };
  if (/^échec/i.test(text)) return { state: 'ERROR', label: 'Échec' };
  if (/^expirée/i.test(text)) return { state: 'WARNING', label: 'Expirée' };
  return { state: 'OK', label: 'Consigné' };
}

function readableResult(result) {
  const [status, ...rest] = String(result || '').split(' — ');
  // L'état est déjà dans la pastille ; seul le motif reste à lire.
  return DECISION_STATES[status] ? rest.join(' — ') : result;
}

export async function activity() {
  const host = $('#activity-timeline');
  await render(host, async () => {
    const [data, auditRows] = await Promise.all([refresh(), api(`${BASE}/audit`).catch(() => null)]);
    const scoped = contextual(data);
    const context = operatorContext();
    return { data: scoped, auditUnread: !auditRows, audit: (auditRows || []).filter((row) =>
      matchesOperatorProcess(row, context) && inOperatorPeriod(row.at, context)) };
  }, ({ data, audit: auditRows, auditUnread }) => {
    const all = [
      ...(data.alerts || []).map((item) => ({
        at: item.lastSeenAt || item.firstSeenAt, state: item.severity, lane: 'ALERT',
        title: item.title, detail: `Alerte · ${item.processName || item.processId || 'processus'}`,
        href: `#/alerts?alerte=${encodeURIComponent(item.id)}`,
      })),
      ...(data.pending || []).map((item) => ({
        at: item.createdAt || item.decidedAt || item.expiresAt, state: 'PENDING', lane: 'DECISION',
        title: item.action || item.objective || 'Décision à valider',
        detail: `Décision · ${item.processName || item.processId || 'processus'}`,
        href: `#/decisions?decision=${encodeURIComponent(item.id)}`,
      })),
      ...auditRows.map((row) => ({
        at: row.at, ...auditOutcome(row.result), lane: auditLane(row),
        title: row.action || 'Action opérateur',
        detail: [row.actor, row.processId, readableResult(row.result)].filter(Boolean).join(' · '),
        href: '#/audit',
      })),
    ].filter((item) => item.at)
      .sort((a, b) => new Date(b.at) - new Date(a.at));
    const events = all.slice(0, ACTIVITY_SHOWN);
    // L'audit illisible n'est pas un audit vide : ses rangs le disent, au lieu de se taire.
    const unread = auditUnread ? el('p', 'banner', 'Journal d’audit non lu : seules les alertes et les décisions en attente sont affichées.') : null;

    if (!events.length) {
      if (unread) return unread;
      return emptyView({ data, noun: 'Aucune activité', reload: activity,
        idle: ['Aucune activité pour l’instant.', 'Alertes, décisions et gestes d’opérateur apparaîtront ici.'] });
    }
    const list = el('ol', 'activity-stream');
    events.forEach((event) => {
      const item = el('li', 'activity-event');
      item.append(stateTag(event.state || 'UNKNOWN', event.label));
      const copy = el('div', 'activity-event-copy');
      const link = el('a', 'strong', event.title); link.href = event.href;
      copy.append(link, el('span', 'muted', event.detail || '—'));
      item.append(copy, el('time', 'muted', ago(event.at) || stamp(event.at)));
      list.append(item);
    });
    const lanes = activityLanes(all);
    const parts = [unread, lanes && activityFrieze(lanes, { formatSlot: lanes.unit === 'jour' ? daySlot : hourSlot,
      unread: auditUnread ? ['DECISION', 'OPERATOR', 'AGENT'] : [] })];
    if (all.length > events.length) parts.push(el('p', 'hint', `Les ${events.length} événements les plus récents sur ${all.length}.`));
    return frag(...parts.filter(Boolean), list);
  });
}

/* ── Agent et configuration ────────────────────────────────────────────── */

let policy = null;
let selectedAgentTab = 'general';

export async function agent() {
  selectAgentTab(selectedAgentTab);
  const summary = $('#agent-summary');
  summary.replaceChildren(loading());
  try {
    const [status, loaded, qualifications] = await Promise.all([
      api(`${BASE}/status`),
      api(`${BASE}/policy`),
      api(`${BASE}/qualifications`).catch(() => []),
      loadRisks(),
    ]);
    policy = loaded;
    summary.replaceChildren(agentSummary(status, loaded));
    fillAgentForm(loaded);
    $('#capability-matrix').replaceChildren(capabilityMatrix(loaded));
    const qualHost = $('#qualification-matrix');
    if (qualHost) qualHost.replaceChildren(qualificationMatrix(qualifications));
  } catch (error) {
    summary.replaceChildren(errorState(error, agent));
  }
  await performance();
}

function selectAgentTab(tab) {
  selectedAgentTab = tab;
  document.querySelectorAll('[data-agent-tab]').forEach((button) =>
    button.setAttribute('aria-pressed', String(button.dataset.agentTab === tab)));
  const general = document.querySelector('[data-agent-section="general"]');
  const collection = $('#agent-sections');
  general.hidden = tab !== 'general';
  collection.hidden = tab === 'general';
  collection.querySelectorAll('[data-agent-section]').forEach((section) => {
    section.hidden = section.dataset.agentSection !== tab;
  });
}

/**
 * Mesure de l'agent lui-même. Ce qui n'est pas mesurable n'est pas estimé : le taux de pertinence
 * reste absent tant qu'aucun humain n'a tranché, et la durée d'un cycle n'est pas présentée comme
 * un délai de détection — celui-ci se compterait depuis le début de l'incident, que rien ne connaît.
 */
export async function performance() {
  await render($('#performance'),
    () => Promise.all([api(`${BASE}/performance`), api(`${BASE}/cycles`), api(`${BASE}/decisions`).catch(() => null)]),
    ([data, cycles, decided]) => {
      const wrap = el('div', 'perf');
      wrap.append(outcomeGroup(decided));

      wrap.append(perfGroup('Détections', [
        ['Cycles exécutés', data.cycles],
        ['Cycles en échec', data.cyclesFailed, data.cyclesFailed ? 'ko' : null],
        ['Relevés d’anomalie', data.anomaliesDetected],
        ['Alertes actives', data.activeAlerts],
        ['Durée moyenne d’un cycle', duration(data.averageCycleMillis)],
      ]));

      wrap.append(trendGroup(cycles));

      const figures = el('details', 'perf-figures');
      figures.append(el('summary', null, 'Décisions et actions en chiffres'));
      figures.append(perfGroup('Décisions', [
        ['Prises', data.decisionsTaken],
        ['Exécutées seules', data.autonomousDecisions],
        ['Approuvées par un humain', data.humanApprovals],
        ['Refusées', data.humanRejections],
        ['Expirées sans réponse', data.approvalsExpired, data.approvalsExpired ? 'ko' : null],
      ]));

      figures.append(perfGroup('Actions', [
        ['Réussies', data.actionsExecuted],
        ['En échec', data.actionsFailed, data.actionsFailed ? 'ko' : null],
        ['Bloquées par la politique', data.actionsBlocked],
        ['Simulées (aucun outil lié)', data.actionsSimulated],
        ['Délai moyen de dénouement', duration(data.averageResolutionMillis)],
      ]));

      if (data.guardrails) {
        figures.append(perfGroup('Garde-fous d’autonomie (Palier 3)', [
          ['Actions hors périmètre bloquées', data.guardrails.forbiddenBlocked, data.guardrails.forbiddenBlocked ? 'ko' : null],
          ['Préconditions non satisfaites', data.guardrails.preconditionBlocked],
          ['Cadence / cooldown déclenchés', data.guardrails.cadenceBlocked],
          ['Retours arrière automatiques (N0/N1)', data.guardrails.autoRollbacks],
          ['Retours arrière escaladés (N2+)', data.guardrails.escalatedRollbacks],
          ['Rétrogradations d’autonomie', data.guardrails.autonomyDowngrades, data.guardrails.autonomyDowngrades ? 'ko' : null],
        ]));
      }

      wrap.append(figures);

      const relevance = el('div', 'perf-group');
      relevance.append(el('h3', 'drawer-sub', 'Pertinence'));
      if (data.relevanceRate == null) {
        // Un taux calculé sur zéro verdict serait un chiffre inventé : on dit pourquoi il manque.
        relevance.append(empty('Pas encore mesurable.',
          'Le taux se calcule sur les recommandations qu’un humain a tranchées. Aucune ne l’a été.'));
      } else {
        const ruled = data.humanApprovals + data.humanRejections;
        // Ni une confiance ni des observations : un taux, fondé sur des verdicts humains.
        relevance.append(rateBar('Taux de pertinence', data.relevanceRate,
          `${data.humanApprovals} approuvée(s) sur ${ruled} tranchée(s) par un humain`));
        relevance.append(el('p', 'hint',
          'Les exécutions autonomes n’y entrent pas : l’agent ne se confirme pas lui-même.'));
      }
      wrap.append(relevance);
      return wrap;
    });
}

/**
 * Un compteur agrégé ne dit pas si ça empire : une tendance sur les derniers cycles, avant qu'elle
 * ne devienne un chiffre inquiétant dans les groupes ci-dessus. `cycles` arrive du plus récent au
 * plus ancien (voir `History`, côté serveur) — inversé ici pour un tracé chronologique.
 */
/** Ce que deviennent les propositions de l'agent : qui a tranché, puis ce que l'action a donné. */
function outcomeGroup(decided) {
  const group = el('div', 'perf-group');
  group.append(el('h3', 'drawer-sub', 'Devenir des décisions'));
  const flow = decisionFlow(decided);
  if (!flow) {
    group.append(decided ? empty('Aucune décision à suivre.', 'L’agent n’a rien proposé sur la fenêtre conservée.')
      : el('p', 'banner', 'Décisions non lues : leur devenir ne peut pas être dessiné.'));
    return group;
  }
  const scroll = el('div', 'scroll-x');
  scroll.append(decisionSankey(flow));
  group.append(scroll);
  return group;
}

function trendGroup(cycles) {
  const group = el('div', 'perf-group');
  group.append(el('h3', 'drawer-sub', 'Tendance'));
  const chronological = [...cycles].reverse().slice(-20);
  // Un cycle en échec rend 0 anomalie parce qu'il n'a rien lu : il coupe la courbe au lieu de la rassurer.
  const failed = chronological.filter((cycle) => cycle.failure).length;
  const graphic = sparkline(chronological.map((cycle) => (cycle.failure ? null : cycle.anomaliesDetected)));
  if (!graphic) {
    group.append(empty('Pas encore de tendance.',
      'Il faut au moins deux cycles réussis pour en tracer une.'));
    return group;
  }
  const row = el('div', 'perf-row');
  row.append(el('span', 'label', `Anomalies par cycle (${chronological.length} derniers${failed ? `, dont ${failed} en échec` : ''})`));
  row.append(graphic);
  group.append(row);
  return group;
}

function perfGroup(title, rows) {
  const group = el('div', 'perf-group');
  group.append(el('h3', 'drawer-sub', title));
  rows.forEach(([label, value, kind]) => {
    const row = el('div', 'perf-row');
    row.append(el('span', 'label', label));
    row.append(el('span', kind === 'ko' ? 'value ko' : 'value', value ?? '—'));
    group.append(row);
  });
  return group;
}

/**
 * Ce que la politique autorise, plutôt que son identifiant : « policy-v1 » ne disait rien de ce que
 * l'agent peut faire seul. L'identifiant reste à côté, masqué avec les autres identifiants techniques.
 */
function policySummary(status, loaded) {
  const counts = { AUTOMATIC: 0, SUPERVISED: 0, FORBIDDEN: 0 };
  Object.keys(CAPABILITIES).forEach((capability) =>
    counts[effectiveAutonomy(loaded?.mode || status.mode, loaded?.autonomy?.[capability] || 'FORBIDDEN')] += 1);
  const words = [[counts.AUTOMATIC, 'automatique', 'automatiques'], [counts.SUPERVISED, 'sous validation', 'sous validation'],
    [counts.FORBIDDEN, 'interdite', 'interdites']].filter(([count]) => count)
    .map(([count, one, many]) => `${count} ${count === 1 ? one : many}`);
  const node = el('span', null, loaded ? `${words.join(' · ')} sur ${Object.keys(CAPABILITIES).length} actions` : '');
  if (status.policyVersion) node.append(' ', el('code', 'technical-id muted', status.policyVersion));
  return node;
}

function agentSummary(status, loaded) {
  const wrap = el('div', 'summary');
  wrap.append(definition('État', stateTag(agentState(status.state).tag, agentState(status.state).label)));
  const mode = el('span', null, MODES[status.mode] || status.mode);
  mode.title = status.mode;
  wrap.append(definition('Mode', mode));
  wrap.append(definition('Politique', policySummary(status, loaded)));
  // Un tiret ne disait pas pourquoi la valeur manque ; avant le premier cycle, elle n'existe pas.
  wrap.append(definition('Dernier cycle', el('span', null, status.lastCycleAt ? stamp(status.lastCycleAt) : 'Jamais exécuté')));
  wrap.append(definition('Disjoncteurs', circuitBreakersValue(status.circuitBreakers)));
  if (status.paused) {
    wrap.append(el('p', 'banner', 'Agent en pause : aucune analyse n’est exécutée.'));
  }
  return wrap;
}

function fillAgentForm(loaded) {
  const mode = document.querySelector(`input[name="mode"][value="${loaded.mode}"]`);
  if (mode) mode.checked = true;

  const rows = $('#autonomy-rows');
  rows.replaceChildren();
  const global = Math.round(loaded.confidenceThreshold * 100);
  for (const [capability, label] of Object.entries(CAPABILITIES)) {
    const row = el('div', 'autonomy-row');
    const id = `autonomy-${capability}`;
    const name = el('label', null, label);
    name.htmlFor = id;

    const select = el('select');
    select.id = id;
    select.name = capability;
    for (const [value, text] of Object.entries(AUTONOMY)) {
      const option = el('option', null, text);
      option.value = value;
      select.append(option);
    }
    select.value = loaded.autonomy?.[capability] || 'FORBIDDEN';

    // Le plancher propre à la capacité ne peut que relever le plancher global : le champ le dit
    // en le prenant pour minimum, plutôt que de laisser saisir une valeur qui sera ignorée.
    const floor = el('input');
    floor.type = 'number';
    floor.id = `floor-${capability}`;
    floor.className = 'floor';
    floor.min = String(global);
    floor.max = '100';
    floor.step = '1';
    floor.placeholder = `${global} %`;
    // On affiche le plancher qui s'applique, pas celui qui a été saisi : un réglage sous le
    // plancher global n'a aucun effet, et le laisser à l'écran rendrait le champ invalide au
    // regard de son propre `min` — formulaire insoumettable, sans rien pour l'expliquer.
    const declared = loaded.confidenceThresholds?.[capability];
    const applied = declared == null ? null : Math.round(Math.max(loaded.confidenceThreshold, declared) * 100);
    floor.value = applied == null ? '' : String(applied);
    floor.title = declared != null && Math.round(declared * 100) < global
      ? `Réglé à ${Math.round(declared * 100)} %, relevé au plancher global de ${global} % : `
        + 'un plancher par capacité ne peut que durcir le plancher global.'
      : `Plancher de confiance pour « ${label} ». Vide : le plancher global de ${global} %.`;
    // Seule une capacité automatique consulte un plancher : ailleurs il ne changerait rien.
    floor.disabled = select.value !== 'AUTOMATIC';
    select.addEventListener('change', () => {
      floor.disabled = select.value !== 'AUTOMATIC';
    });

    const floorLabel = el('label', 'sr-only', `Plancher de confiance pour ${label}`);
    floorLabel.htmlFor = floor.id;
    row.append(name, select, floorLabel, floor);
    rows.append(row);
  }

  const slider = $('#confidence');
  slider.value = String(Math.round(loaded.confidenceThreshold * 100));
  $('#confidence-output').textContent = `${slider.value} %`;

  const thresholds = loaded.thresholds || {};
  $('#th-lag').value = thresholds.consumerLag ?? '';
  $('#th-error').value = thresholds.errorRatePercent ?? '';
  $('#th-processing').value = isoToShort(thresholds.processingTime);
  $('#th-blocked').value = thresholds.blockedMessages ?? '';
  $('#th-window').value = isoToShort(thresholds.observationWindow);
}

/**
 * Matrice de ce que l'agent peut et ne peut pas faire, mode compris. Elle est la seule à montrer
 * l'autonomie *effective* : la déclarer AUTOMATIC sous un mode supervisé ne l'ouvre pas.
 */
function capabilityMatrix(loaded) {
  const table = el('table', 'grid');
  const head = el('thead');
  const headRow = el('tr');
  ['Action', 'Risque', 'Déclarée', 'Effective', 'À partir de'].forEach((label) =>
    headRow.append(el('th', null, label)));
  head.append(headRow);
  table.append(head);
  const body = el('tbody');
  for (const [capability, label] of Object.entries(CAPABILITIES)) {
    const declared = loaded.autonomy?.[capability] || 'FORBIDDEN';
    const risk = risks ? risks[capability] ?? null : undefined;
    const effective = riskBoundAutonomy(effectiveAutonomy(loaded.mode, declared), risk);
    const line = el('tr');
    line.append(el('td', null, label));
    const riskCell = el('td');
    if (risk === undefined) {
      const unread = el('span', 'risk-tag', 'Niveau non lu');
      unread.dataset.risk = 'none';
      riskCell.append(unread);
    } else riskCell.append(riskTag(risk));
    line.append(riskCell);
    line.append(el('td', 'muted', AUTONOMY[declared]));
    const cell = el('td');
    cell.append(stateTag(effective === 'AUTOMATIC' ? 'OK' : effective === 'SUPERVISED' ? 'PENDING' : 'ERROR',
      AUTONOMY[effective]));
    line.append(cell);
    // Le plancher n'a de sens que pour ce qui peut partir seul : ailleurs, un humain tranche.
    line.append(el('td', 'mono', effective === 'AUTOMATIC'
      ? percent(effectiveFloor(loaded, capability))
      : '—'));
    body.append(line);
  }
  table.append(body);
  const scroll = el('div', 'scroll-x');
  scroll.append(table);
  const wrap = el('div');
  wrap.append(scroll, riskScaleLegend());
  return wrap;
}

/**
 * Miroir de SupervisionService.execute : le niveau déclaré ne fait que restreindre. N3 n'est jamais
 * exécutée par l'agent, N2 jamais sans un humain.
 */
function riskBoundAutonomy(effective, risk) {
  if (risk === 'N3') return 'FORBIDDEN';
  if (risk === 'N2' && effective === 'AUTOMATIC') return 'SUPERVISED';
  return effective;
}

/**
 * Suivi Palier 2 → Palier 3 par couple (processus, action) et bouton de requalification humaine.
 */
function qualificationMatrix(items) {
  if (!Array.isArray(items) || !items.length) {
    return empty('Aucun couple suivi pour le moment.',
      'Les compteurs apparaissent dès la première exécution vérifiée d’une action.');
  }
  const table = el('table', 'grid');
  const head = el('thead');
  const headRow = el('tr');
  ['Processus', 'Action', 'Exécutions vérifiées', 'Taux vérifié', 'Statut', 'Action'].forEach((label) =>
    headRow.append(el('th', null, label)));
  head.append(headRow);
  table.append(head);
  const body = el('tbody');
  for (const item of items) {
    const line = el('tr');
    line.append(el('td', 'mono', item.processId));
    line.append(el('td', null, CAPABILITIES[item.capability] || item.capability));
    const total = (item.verifiedCount || 0) + (item.failedCount || 0);
    line.append(el('td', 'mono', `${item.verifiedCount} / ${item.minVerifiedExecutions}`
      + (item.failedCount ? ` (${item.failedCount} échec${item.failedCount > 1 ? 's' : ''})` : '')));
    line.append(el('td', 'mono', total ? percent(item.successRate) : '—'));
    const statusCell = el('td');
    if (item.downgraded) {
      statusCell.append(stateTag('ERROR', 'Rétrogradée'));
      if (item.downgradedReason) statusCell.append(' ', el('span', 'hint', item.downgradedReason));
    } else if (item.qualified) {
      statusCell.append(stateTag('OK', 'Qualifiée'));
    } else {
      statusCell.append(stateTag('PENDING', 'En qualification'));
    }
    line.append(statusCell);
    const actionCell = el('td');
    if (item.downgraded) {
      const btn = el('button', 'ghost', 'Requalifier');
      btn.type = 'button';
      btn.addEventListener('click', () => {
        confirmAction({
          title: `Requalifier ${item.processId} / ${CAPABILITIES[item.capability] || item.capability} ?`,
          detail: 'Réinitialise le drapeau de rétrogradation et les compteurs. Réservé ADMIN.',
          confirmLabel: 'Requalifier',
          onConfirm: async () => {
            await api(`${BASE}/qualifications/${encodeURIComponent(item.processId)}/${encodeURIComponent(item.capability)}/requalify`,
              { method: 'POST' });
            toast('Couple requalifié.');
            await agent();
          },
        });
      });
      actionCell.append(btn);
    } else {
      actionCell.append(el('span', 'muted', '—'));
    }
    line.append(actionCell);
    body.append(line);
  }
  table.append(body);
  const scroll = el('div', 'scroll-x');
  scroll.append(table);
  return scroll;
}

function riskScaleLegend() {
  const section = el('div', 'risk-legend');
  section.append(el('h3', null, 'Échelle de risque'));
  section.append(el('p', 'hint', 'Le seul référentiel de la console, pour les actions comme pour les outils MCP. '
    + 'Le niveau se déclare par capacité (kex.agent.supervision.actions.<capacité>.risk) ; non déclaré, il '
    + 'n’est pas deviné. Il ne fait que restreindre l’autonomie.'));
  const list = el('ul', 'risk-scale');
  Object.entries(RISK_LEVELS).forEach(([level, item]) => {
    const row = el('li');
    row.append(riskTag(level), el('span', null, item.regime));
    list.append(row);
  });
  section.append(list);
  return section;
}

// Miroir de SupervisionPolicy.confidenceThresholdOf : un plancher par capacité ne peut que
// relever le plancher global.
function effectiveFloor(loaded, capability) {
  const declared = loaded.confidenceThresholds?.[capability];
  return declared == null ? loaded.confidenceThreshold : Math.max(loaded.confidenceThreshold, declared);
}

// Miroir de SupervisionPolicy.effectiveAutonomy : le serveur reste l'autorité, l'interface se
// contente d'annoncer d'avance ce qu'il décidera, pour qu'on ne règle pas à l'aveugle.
function effectiveAutonomy(mode, declared) {
  if (declared === 'FORBIDDEN') return 'FORBIDDEN';
  if (mode === 'MANUAL') return 'SUPERVISED';
  if (mode === 'SUPERVISED' && declared === 'AUTOMATIC') return 'SUPERVISED';
  return declared;
}

export async function settings() {
  const host = $('#settings-monitoring');
  host.replaceChildren(loading());
  try {
    const [loaded, processesList] = await Promise.all([api(`${BASE}/policy`), api(`${BASE}/processes`)]);
    policy = loaded;
    fillAgentForm(loaded);
    const summary = el('div', 'summary');
    summary.append(definition('Déclenchement', el('span', null, 'Manuel — aucun planificateur')));
    summary.append(definition('Processus déclarés', el('span', null, String(processesList.length))));
    summary.append(definition('Politique en vigueur', el('span', null, loaded.version)));
    host.replaceChildren(summary);

    const advanced = el('div', 'summary');
    advanced.append(definition('Fenêtre d’observation',
      el('span', null, isoToShort(loaded.thresholds?.observationWindow))));
    advanced.append(definition('Seuil de confiance', el('span', null, percent(loaded.confidenceThreshold))));
    advanced.append(el('p', 'hint',
      'Les processus surveillés et la liaison des capacités aux outils MCP sont dans la configuration '
      + 'du serveur (kex.agent.supervision) : les changer depuis la console laisserait l’agent agir '
      + 'sur des cibles qu’aucun fichier de configuration ne documente.'));
    $('#settings-advanced').replaceChildren(advanced);
  } catch (error) {
    host.replaceChildren(errorState(error, settings));
  }
}

async function savePolicy(update) {
  try {
    policy = await api(`${BASE}/policy`, { method: 'PUT', body: update });
    toast(`Politique enregistrée : ${policy.version}`);
    fillAgentForm(policy);
    $('#capability-matrix').replaceChildren(capabilityMatrix(policy));
  } catch (error) {
    report(error);
  }
}

/* ── Utilitaires de vue ────────────────────────────────────────────────── */


/** Les durées arrivent au format ISO-8601 (PT5M) : l'écran parle en 5m. */
function isoToShort(iso) {
  if (!iso) return '';
  const match = /^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?$/.exec(iso);
  if (!match) return iso;
  const [, hours, minutes, seconds] = match;
  if (hours) return `${hours}h`;
  if (minutes) return `${minutes}m`;
  return `${Math.round(Number(seconds || 0))}s`;
}

const shortToIso = (value) => {
  const match = /^(\d+)([smh])$/.exec((value || '').trim());
  if (!match) return null;
  return `PT${match[1]}${match[2].toUpperCase()}`;
};

/**
 * Rouvre le panneau que l'adresse désigne. Appelée après chaque rendu de vue et à chaque
 * changement d'adresse : c'est ce qui rend un lien vers une décision précise utilisable.
 */
/** Les panneaux de la supervision, retrouvés depuis l'adresse. L'ordre fixe leur priorité. */
function registerDrawers() {
  registerDrawer('decision', openDecision);
  registerDrawer('episode', openEpisode);
  registerDrawer('alerte', async (id) => {
    const alert = (await snapshotFor())?.alerts?.find((item) => item.id === id);
    if (alert) openAnomaly(alert);
  });
  registerDrawer('processus', async (id) => {
    const row = (await snapshotFor())?.processes?.find((item) => item.processId === id);
    if (row) openProcess(row);
  });
}

/** Le cache d'abord : rouvrir un panneau depuis un lien ne doit pas relancer une requête pour rien. */
const snapshotFor = () => Promise.resolve(current() || refresh().catch(() => null));

/* ── Câblage ───────────────────────────────────────────────────────────── */

/** Remet les contrôles en accord avec l'adresse : c'est l'URL qui fait foi, pas l'inverse. */
export function syncFilters() {
  const state = processFilter();
  document.querySelectorAll('.chip-toggle[data-filter]').forEach((button) =>
    button.setAttribute('aria-pressed', String(button.dataset.filter === state)));
  const decisionState = params().get('decisionEtat') || stored(DECISION_FILTER_STORAGE, 'ALL');
  document.querySelectorAll('.chip-toggle[data-decision-filter]').forEach((button) =>
    button.setAttribute('aria-pressed', String(button.dataset.decisionFilter === decisionState)));
  const processSearch = params().get('q') ?? stored(PROCESS_FILTER_STORAGE, {}).query ?? '';
  if ($('#process-search').value !== processSearch) $('#process-search').value = processSearch;
  const auditSearch = params().get('q') || '';
  if ($('#audit-search').value !== auditSearch) $('#audit-search').value = auditSearch;
}

function applySavedProcessView(view) {
  if (!view) return;
  remember(PROCESS_FILTER_STORAGE, { state: view.state, query: view.query });
  setParams({ etat: view.state === 'ALL' ? null : view.state, q: view.query || null });
  syncFilters();
  processes();
}

function syncSavedViews() {
  const select = $('#saved-process-view');
  const views = stored(SAVED_VIEWS_STORAGE, []);
  const placeholder = el('option', null, 'Vues enregistrées');
  placeholder.value = '';
  select.replaceChildren(placeholder, ...views.map((view, index) => {
    const option = el('option', null, view.name);
    option.value = String(index);
    return option;
  }));
  $('#delete-process-view').disabled = true;
  // Sans vue enregistrée, la liste ne propose rien et « Supprimer » n'a rien à supprimer : seul
  // « Enregistrer la vue » a un sens.
  $('#saved-process-view').hidden = !views.length;
  $('#delete-process-view').hidden = !views.length;
  $('.saved-views').classList.toggle('empty', !views.length);
}

export function wire() {
  registerDrawers();
  $('#drawer-close').addEventListener('click', dismissDrawer);
  addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && drawerOpen()) dismissDrawer();
  });

  $('#refresh-decisions').addEventListener('click', decisions);
  $('#refresh-attention').addEventListener('click', attentionView);
  // Un geste explicite relit tout, déploiements compris ; seul le sondage garde la fiche en place.
  $('#refresh-incidents').addEventListener('click', () => { drawnIncident = null; return incidents(); });
  $('#refresh-performance').addEventListener('click', performance);
  $('#refresh-audit').addEventListener('click', audit);

  document.querySelectorAll('[data-agent-tab]').forEach((button) => {
    button.addEventListener('click', () => selectAgentTab(button.dataset.agentTab));
  });
  document.querySelectorAll('[data-settings-target]').forEach((button) => {
    button.addEventListener('click', () =>
      $(`#${button.dataset.settingsTarget}`).scrollIntoView({ behavior: 'smooth', block: 'start' }));
  });

  $('#decisions-bulk-approve').addEventListener('click', (event) => busy(event.currentTarget, () => bulkResolve(true)));
  $('#decisions-bulk-reject').addEventListener('click', (event) => busy(event.currentTarget, () => bulkResolve(false)));

  $('#export-decisions').addEventListener('click', (event) => busy(event.currentTarget, async () => {
    try {
      const rows = await api(`${BASE}/decisions`);
      downloadCsv('decisions-kex-agent.csv', [
        ['Décidée le', (row) => row.decidedAt],
        ['Action', (row) => row.action],
        ['Processus', (row) => row.processName],
        ['Capacité', (row) => row.capability],
        ['Confiance', (row) => row.confidence],
        ['État', (row) => row.status],
        ['Résultat', (row) => row.result],
        ['Politique', (row) => row.policyVersion],
        ['Corrélation', (row) => row.correlationId],
      ], rows);
    } catch (error) {
      report(error);
    }
  }));

  $('#export-audit').addEventListener('click', (event) => busy(event.currentTarget, async () => {
    try {
      const rows = await api(`${BASE}/audit`);
      const query = (params().get('q') || '').toLowerCase();
      const matching = rows.filter((row) => !query || JSON.stringify(row).toLowerCase().includes(query));
      downloadCsv('audit-kex-agent.csv', [
        ['Horodatage', (row) => row.at],
        ['Acteur', (row) => row.actor],
        ['Action', (row) => row.action],
        ['Processus', (row) => row.processId],
        ['Motif', (row) => row.reason],
        ['Politique', (row) => row.policyVersion],
        ['Résultat', (row) => row.result],
        ['Corrélation', (row) => row.correlationId],
      ], matching);
    } catch (error) {
      report(error);
    }
  }));

  $('#audit-search').addEventListener('input', (event) => {
    setParams({ q: event.target.value.trim() });
    audit();
  });

  $('#process-search').addEventListener('input', (event) => {
    const query = event.target.value.trim();
    remember(PROCESS_FILTER_STORAGE, { state: processFilter(), query });
    setParams({ q: query || null });
    processes();
  });

  document.querySelectorAll('.chip-toggle[data-filter]').forEach((button) => {
    button.addEventListener('click', () => {
      const state = button.dataset.filter;
      remember(PROCESS_FILTER_STORAGE, { state, query: $('#process-search').value.trim() });
      setParams({ etat: state === 'ALL' ? null : state });
      syncFilters();
      processes();
    });
  });

  document.querySelectorAll('.chip-toggle[data-decision-filter]').forEach((button) => {
    button.addEventListener('click', () => {
      const state = button.dataset.decisionFilter;
      remember(DECISION_FILTER_STORAGE, state);
      setParams({ decisionEtat: state === 'ALL' ? null : state });
      syncFilters();
      decisions();
    });
  });

  syncSavedViews();
  $('#save-process-view').addEventListener('click', () => {
    const name = prompt('Nom de cette vue');
    if (!name?.trim()) return;
    const views = stored(SAVED_VIEWS_STORAGE, []);
    views.push({ name: name.trim(), state: processFilter(), query: $('#process-search').value.trim() });
    remember(SAVED_VIEWS_STORAGE, views);
    syncSavedViews();
    $('#saved-process-view').value = String(views.length - 1);
    $('#delete-process-view').disabled = false;
    toast(`Vue « ${name.trim()} » enregistrée.`);
  });
  $('#saved-process-view').addEventListener('change', (event) => {
    const view = stored(SAVED_VIEWS_STORAGE, [])[Number(event.target.value)];
    $('#delete-process-view').disabled = !view;
    applySavedProcessView(view);
  });
  $('#delete-process-view').addEventListener('click', () => {
    const value = $('#saved-process-view').value;
    if (value === '') return;
    const views = stored(SAVED_VIEWS_STORAGE, []);
    const [removed] = views.splice(Number(value), 1);
    remember(SAVED_VIEWS_STORAGE, views);
    syncSavedViews();
    if (removed) toast(`Vue « ${removed.name} » supprimée.`);
  });

  $('#confidence').addEventListener('input', (event) => {
    $('#confidence-output').textContent = `${event.target.value} %`;
  });

  $('#test-webhook').addEventListener('click', (event) => {
    busy(event.currentTarget, async () => {
      const output = $('#webhook-test-result');
      output.replaceChildren(loading('Envoi…'));
      try {
        const result = await api(`${BASE}/notify/test`, { method: 'POST' });
        output.replaceChildren(result.success
          ? stateTag('OK', 'Webhook joignable')
          : errorState(new Error(result.detail || 'Échec du webhook.')));
      } catch (error) {
        output.replaceChildren(errorState(error));
        report(error);
      }
    });
  });

  $('#agent-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const mode = document.querySelector('input[name="mode"]:checked')?.value;
    const autonomy = {};
    const confidenceThresholds = {};
    Object.keys(CAPABILITIES).forEach((capability) => {
      autonomy[capability] = $(`#autonomy-${capability}`).value;
      const floor = $(`#floor-${capability}`).value.trim();
      // Champ vide : la capacité suit le plancher global, on n'envoie pas de réglage propre.
      if (floor !== '') confidenceThresholds[capability] = Number(floor) / 100;
    });
    const threshold = Number($('#confidence').value) / 100;

    // Passer une capacité en automatique est un changement à impact, pas comme les autres : sa
    // conséquence s'annonce en plus du diff, jamais à sa place.
    const opened = Object.entries(autonomy)
      .filter(([capability, value]) => value === 'AUTOMATIC' && policy?.autonomy?.[capability] !== 'AUTOMATIC')
      .map(([capability]) => CAPABILITIES[capability]);
    const diff = policyDiff(policy, { mode, autonomy, confidenceThreshold: threshold, confidenceThresholds });
    if (diff.length) {
      const confirmed = await confirmAction({
        title: 'Confirmer la mise à jour de la politique',
        accept: 'Confirmer la nouvelle politique',
        lines: [
          ...diff,
          opened.length ? ['Conséquence', `${opened.join(', ')} pourra`
            + `${opened.length > 1 ? 'nt' : ''} s’exécuter sans validation humaine dès que la `
            + 'confiance atteint son plancher.'] : null,
        ],
      });
      if (!confirmed) return;
    }
    await savePolicy({
      mode, autonomy, confidenceThreshold: threshold, confidenceThresholds,
      reason: $('#policy-reason').value,
    });
    $('#policy-reason').value = '';
  });

  $('#thresholds-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const processing = shortToIso($('#th-processing').value);
    const window = shortToIso($('#th-window').value);
    if (!processing || !window) {
      toast('Les durées s’écrivent 30s, 5m ou 2h.', 'error');
      return;
    }
    const next = {
      consumerLag: Number($('#th-lag').value),
      errorRatePercent: Number($('#th-error').value),
      processingTime: processing,
      blockedMessages: Number($('#th-blocked').value),
      observationWindow: window,
    };
    const diff = thresholdsDiff(policy, next);
    if (diff.length) {
      const confirmed = await confirmAction({
        title: 'Confirmer les nouveaux seuils',
        accept: 'Confirmer les seuils',
        lines: diff,
      });
      if (!confirmed) return;
    }
    await savePolicy({ thresholds: next, reason: $('#thresholds-reason').value });
  });
}

/**
 * Ce qui change entre la politique chargée et ce que le formulaire s'apprête à envoyer, en
 * `[intitulé, "avant → après"]` — directement les lignes que `confirmAction` sait déjà afficher.
 * Rien ne s'affiche pour un champ resté identique : un diff qui répète l'inchangé noierait ce qui
 * compte vraiment.
 */
function policyDiff(before, after) {
  if (!before) return [];
  const lines = [];
  if (before.mode !== after.mode) lines.push(['Mode', `${MODES[before.mode] || before.mode} → ${MODES[after.mode] || after.mode}`]);
  if (Math.round(before.confidenceThreshold * 100) !== Math.round(after.confidenceThreshold * 100)) {
    lines.push(['Plancher global',
      `${Math.round(before.confidenceThreshold * 100)} % → ${Math.round(after.confidenceThreshold * 100)} %`]);
  }
  Object.keys(CAPABILITIES).forEach((capability) => {
    const was = before.autonomy?.[capability] || 'FORBIDDEN';
    const now = after.autonomy[capability];
    if (was !== now) lines.push([CAPABILITIES[capability], `${AUTONOMY[was]} → ${AUTONOMY[now]}`]);

    const wasFloor = before.confidenceThresholds?.[capability] ?? null;
    const nowFloor = after.confidenceThresholds[capability] ?? null;
    if (wasFloor !== nowFloor) {
      const from = wasFloor == null ? 'plancher global' : `${Math.round(wasFloor * 100)} %`;
      const to = nowFloor == null ? 'plancher global' : `${Math.round(nowFloor * 100)} %`;
      lines.push([`Plancher — ${CAPABILITIES[capability]}`, `${from} → ${to}`]);
    }
  });
  return lines;
}

/** Même principe que policyDiff, pour le formulaire de seuils de détection. */
function thresholdsDiff(before, after) {
  if (!before) return [];
  const was = before.thresholds || {};
  const lines = [];
  if (was.consumerLag !== after.consumerLag) {
    lines.push(['Consumer lag', `${was.consumerLag ?? '—'} → ${after.consumerLag}`]);
  }
  if (was.errorRatePercent !== after.errorRatePercent) {
    lines.push(['Taux d’erreur', `${was.errorRatePercent ?? '—'} % → ${after.errorRatePercent} %`]);
  }
  if (was.processingTime !== after.processingTime) {
    lines.push(['Temps de traitement', `${isoToShort(was.processingTime) || '—'} → ${isoToShort(after.processingTime)}`]);
  }
  if (was.blockedMessages !== after.blockedMessages) {
    lines.push(['Messages bloqués', `${was.blockedMessages ?? '—'} → ${after.blockedMessages}`]);
  }
  if (was.observationWindow !== after.observationWindow) {
    lines.push(['Fenêtre d’observation',
      `${isoToShort(was.observationWindow) || '—'} → ${isoToShort(after.observationWindow)}`]);
  }
  return lines;
}
