// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Gouvernance de l'agent : la charte, la bibliothèque de compétences approuvées et ce qui attend
// une décision. Trois lectures distinctes d'une même question — que peut dire l'agent de plus que
// son prompt système, et qui l'a autorisé — réunies dans un seul onglet plutôt que dispersées.

import {
  $, ago, api, busy, confirmAction, definition, el, empty, report, stamp, stateTag, toast,
} from './core.js';
import { EQUAL, WITH, blindPairs, preferredSide, tally, tallyLine } from './blind-review.js';

const SKILLS_BASE = '/api/agent/skills';
const CHARTER_BASE = '/api/agent/charter';

export async function governance() {
  await Promise.all([charter(), reviewQueue(), curation(), consolidation()]);
}

/* ── Qui je suis ───────────────────────────────────────────────────────── */

/**
 * Sans jeton reconnu, `/api/agent/whoami` répond 401 comme toute autre route : l'étiquette reste
 * simplement masquée plutôt que d'afficher une erreur qui couvrirait le vrai message, déjà porté
 * par `credential-label` juste au-dessus.
 */
export async function whoami() {
  const label = $('#whoami-label');
  try {
    const data = await api('/api/agent/whoami');
    label.textContent = data.tenant === data.name
      ? `Connecté comme ${data.name}`
      : `Connecté comme ${data.name} · locataire ${data.tenant}`;
    label.hidden = false;
    // Le périmètre de la barre du haut : le locataire, la seule frontière que le serveur déclare.
    const chip = $('#scope-chip');
    if (chip) {
      $('#scope-chip-tenant').textContent = data.tenant;
      chip.hidden = !data.tenant;
    }
    renderDeltaStatus(data.features?.delta);
  }
  catch {
    label.hidden = true;
    if ($('#scope-chip')) $('#scope-chip').hidden = true;
  }
}

function renderDeltaStatus(deltaEnabled) {
  const host = $('#delta-status');
  if (!host || deltaEnabled === undefined) return;
  const wrap = el('p', 'inline delta-status');
  wrap.append(deltaEnabled
    ? stateTag('OK', 'Déduplication delta active')
    : stateTag('UNKNOWN', 'Déduplication delta désactivée'));
  wrap.append(el('span', 'hint', deltaEnabled
    ? 'Les blocs de contexte inchangés sont remplacés par une référence compacte relisible.'
    : 'kex.agent.harness.delta.enabled vaut false.'));
  host.replaceChildren(wrap);
}

function updateGovernanceBadge(count) {
  const badge = $('#governance-pending-badge');
  if (!badge) return;
  const safe = Number(count) || 0;
  if (safe > 0) {
    badge.textContent = String(safe);
    badge.setAttribute('aria-label', `${safe} en attente de revue`);
    badge.hidden = false;
  }
  else {
    badge.textContent = '';
    badge.removeAttribute('aria-label');
    badge.hidden = true;
  }
}

/* ── Charte ────────────────────────────────────────────────────────────── */

let historyLoaded = false;

async function charter() {
  const host = $('#charter-current');
  if (!host.firstChild) host.replaceChildren(el('p', 'state loading', 'Chargement…'));
  try {
    const data = await api(CHARTER_BASE);
    $('#charter-markdown').value = data.markdown || '';
    host.replaceChildren(data.updatedBy ? charterSummary(data)
      : empty('Aucune charte écrite.',
        'Le prompt système reste seul en vigueur tant que personne ne l’a rédigée.'));
  }
  catch (error) {
    host.replaceChildren(el('p', 'state error', error.message));
  }
}

function charterSummary(data) {
  const wrap = el('div', 'summary');
  wrap.append(definition('Écrite par', el('span', null, data.updatedBy)));
  wrap.append(definition('Le', el('span', null, stamp(data.updatedAt))));
  wrap.append(definition('Motif', el('span', null, data.reason || '—')));
  return wrap;
}

async function saveCharter(event) {
  event.preventDefault();
  const markdown = $('#charter-markdown').value;
  const reason = $('#charter-reason').value.trim();
  try {
    await api(CHARTER_BASE, { method: 'PUT', body: { markdown, reason } });
    toast('Charte enregistrée.');
    $('#charter-reason').value = '';
    await charter();
    if (historyLoaded) await charterHistory();
  }
  catch (error) {
    report(error);
  }
}

async function toggleCharterHistory() {
  const host = $('#charter-history');
  host.hidden = !host.hidden;
  if (!host.hidden && !historyLoaded) {
    historyLoaded = true;
    await charterHistory();
  }
}

async function charterHistory() {
  const host = $('#charter-history');
  try {
    const rows = await api(`${CHARTER_BASE}/versions`);
    if (!rows.length) {
      host.replaceChildren(empty('Aucune version antérieure.'));
      return;
    }
    const list = el('ol', 'stack');
    // Le service rend déjà la plus récente d'abord : rien à trier de plus ici.
    rows.forEach((row) => {
      const item = el('li', 'confirm-row');
      item.append(el('span', 'label', `${row.reviewedBy || row.owner} · ${ago(row.reviewedAt || row.createdAt)}`));
      item.append(el('span', 'value muted', row.reviewReason || '—'));
      list.append(item);
    });
    host.replaceChildren(list);
  }
  catch (error) {
    host.replaceChildren(el('p', 'state error', error.message));
  }
}

/* ── File de revue ─────────────────────────────────────────────────────── */

async function reviewQueue({ restoreFocus = false } = {}) {
  const host = $('#skills-review-queue');
  if (!host.firstChild) host.replaceChildren(el('div', 'state loading skeleton skeleton-list'));
  try {
    const rows = await api(`${SKILLS_BASE}/review-queue`);
    updateGovernanceBadge(rows.length);
    host.replaceChildren(rows.length ? reviewQueueList(rows)
      : empty('Aucune compétence en attente.',
        'Une tâche aux résultats vérifiés peut en proposer une ; rien n’attend de décision pour l’instant.'));
    if (restoreFocus) {
      const nextTarget = host.querySelector('article.card button, article.card h3')
        || $('#skills-review-queue-heading');
      nextTarget?.focus();
    }
  }
  catch (error) {
    host.replaceChildren(el('p', 'state error', error.message));
  }
}

const MAX_TOGETHER = 5;

function reviewQueueList(rows) {
  const list = el('div', 'stack');
  // Un rejeu groupé ne se propose que là où il a un sens : deux candidates au moins d'un même
  // propriétaire, le contexte durable étant celui d'une seule bibliothèque.
  const owners = new Map();
  rows.forEach((row) => owners.set(row.owner, (owners.get(row.owner) || 0) + 1));
  const groupable = [...owners.values()].some((count) => count > 1);
  const selected = new Set();
  let bar = null;
  if (groupable) {
    bar = el('div', 'card-actions together-bar');
    const button = el('button', 'ghost', 'Rejouer la sélection ensemble');
    button.type = 'button';
    button.disabled = true;
    const hint = el('span', 'muted', 'Cochez de 2 à 5 compétences d’un même propriétaire.');
    button.addEventListener('click', () => busy(button, () => probeTogether(rows.filter((row) => selected.has(row.id)))));
    bar.append(button, hint);
    bar.refresh = () => {
      const chosen = rows.filter((row) => selected.has(row.id));
      const sameOwner = new Set(chosen.map((row) => row.owner)).size <= 1;
      button.disabled = chosen.length < 2 || chosen.length > MAX_TOGETHER || !sameOwner;
      hint.textContent = !sameOwner ? 'Les compétences d’un rejeu groupé doivent avoir le même propriétaire.'
        : `${chosen.length} sélectionnée(s) — de 2 à ${MAX_TOGETHER}.`;
    };
    list.append(bar);
  }
  rows.forEach((row) => {
    const card = reviewQueueCard(row);
    if (groupable && owners.get(row.owner) > 1) {
      const label = el('label', 'together-pick');
      const box = el('input');
      box.type = 'checkbox';
      box.dataset.together = row.id;
      box.addEventListener('change', () => {
        if (box.checked) selected.add(row.id); else selected.delete(row.id);
        bar.refresh();
      });
      label.append(box, document.createTextNode(' Inclure dans un rejeu groupé'));
      card.querySelector('.card-actions').prepend(label);
    }
    list.append(card);
  });
  return list;
}

async function probeTogether(chosen) {
  const triggers = [...new Set(chosen.flatMap((row) => (row.scope === 'INVARIANT' ? [] : row.triggers || [])))];
  const { confirmed, reason } = await confirmAction({
    title: 'Rejouer une demande sans ces compétences, puis avec toutes à la fois',
    accept: `Rejouer ensemble : ${chosen.length} compétences`,
    lines: [
      ['Compétences', chosen.map((row) => row.title).join(', ')],
      ['Exécution', `${PROBE_REPETITIONS} passes de chaque côté, soit ${PROBE_REPETITIONS * 2} appels au modèle, quel que soit leur nombre.`],
      // Le rejeu groupé montre ce que les procédures font ensemble et ce que les plafonds évincent ;
      // il n'attribue l'écart à aucune — d'où le rejeu seul, qui garde son rôle.
      ['Lecture', 'L’écart revient à l’ensemble : il est joint à chacune, qualifié « confondu ».'],
      triggers.length ? ['Déclencheurs', `La demande doit en citer pour que les compétences de domaine soient indexées : ${triggers.join(', ')}`] : null,
      ['Coût', 'Imputé au budget du locataire propriétaire.'],
    ],
    reasonLabel: 'Demande à rejouer (une question où ces compétences devraient agir)',
    reasonRequired: true,
  });
  if (!confirmed) return;
  try {
    await api(`${SKILLS_BASE}/probe-together`, {
      method: 'POST', body: { ids: chosen.map((row) => row.id), request: reason, repetitions: PROBE_REPETITIONS },
    });
    toast('Rejeu groupé terminé : l’écart est joint à chaque compétence.');
    await reviewQueue();
  }
  catch (error) {
    report(error);
  }
}

function reviewQueueCard(row) {
  const card = el('article', 'card');
  card.dataset.state = 'PENDING';
  const head = el('header');
  head.append(el('h3', null, row.title));
  head.append(stateTag('PENDING', 'En attente'));
  card.append(head);
  card.append(definition('Propriétaire', el('span', null, row.owner)));
  card.append(definition('Proposée', el('span', null, ago(row.createdAt))));
  card.append(definition('Preuve', el('span', 'muted', row.evidence)));
  if (row.verification) {
    card.append(definition('Version', el('span', 'mono', row.verification.version || '—')));
    card.append(definition('Source', el('span', 'mono', row.verification.sourceId || '—')));
    card.append(definition('Validité', el('span', null, row.verification.validUntil || '—')));
  }
  card.append(definition('Portée', el('span', null, scopeLabel(row))));
  const precedents = el('div', 'stack precedents');
  card.append(precedents);
  showPrecedents(row.id, precedents);
  card.append(el('pre', 'dump muted', row.markdown));
  const probes = row.probes || [];
  if (probes.length) card.append(probeSummary(probes[probes.length - 1], row.id));

  const promotionBox = el('div', 'stack promotion-check');
  promotionBox.setAttribute('aria-live', 'polite');
  card.append(promotionBox);

  const actions = el('div', 'card-actions');
  const probe = el('button', 'ghost', 'Rejouer');
  probe.type = 'button';
  probe.setAttribute('aria-label', `Rejouer avec et sans : ${row.title}`);
  probe.addEventListener('click', () => busy(probe, () => probeSkill(row)));
  const promotion = el('button', 'ghost', 'Diagnostic porte SIM');
  promotion.type = 'button';
  promotion.setAttribute('aria-label', `Diagnostic porte SIM : ${row.title}`);
  promotion.addEventListener('click', () => busy(promotion, () => showPromotionCheck(row.id, promotionBox)));
  const reject = el('button', 'ghost danger', 'Rejeter');
  reject.type = 'button';
  reject.setAttribute('aria-label', `Rejeter : ${row.title}`);
  reject.addEventListener('click', () => busy(reject, () => decideSkill(row, false)));
  const approve = el('button', 'primary', 'Approuver');
  approve.type = 'button';
  approve.setAttribute('aria-label', `Approuver : ${row.title}`);
  approve.addEventListener('click', () => busy(approve, () => decideSkill(row, true)));
  actions.append(probe, promotion, reject, approve);
  card.append(actions);
  return card;
}

async function showPromotionCheck(id, host) {
  try {
    const check = await api(`${SKILLS_BASE}/${encodeURIComponent(id)}/promotion-check`);
    const wrap = el('div', 'stack');
    const verdict = check.decision?.accepted
      ? 'Porte SIM : 5 invariants satisfaits (consultatif)'
      : `Porte SIM : non satisfaite — ${check.decision?.rejectReason || 'motif non précisé'}`;
    const banner = el('p', check.decision?.accepted ? 'banner' : 'banner always-on-warning', verdict);
    banner.setAttribute('role', 'status');
    wrap.append(banner);
    const meta = [];
    if (check.latestOutcome) meta.push(`Lecture : ${check.latestOutcome}`);
    if (check.failureClass) meta.push(`Classe d’échec : ${check.failureClass}`);
    if (check.latestContract) {
      const c = check.latestContract;
      meta.push(`Contrat : réf ${c.referencesPassed}/${c.referenceTotal}, cand ${c.candidatesPassed}/${c.candidateTotal}`);
    }
    if (meta.length) wrap.append(el('p', 'muted', meta.join(' · ')));
    if (check.note) wrap.append(el('p', 'muted', check.note));
    host.replaceChildren(wrap);
  }
  catch (error) {
    host.replaceChildren(el('p', 'state error', error.message));
  }
}

const PRECEDENT_VERBS = { REJECTED: 'rejetée', RETIRED: 'retirée' };

/**
 * Ce qu'un humain a déjà écarté sous ce titre ou ce texte. Une procédure de tâche vérifiée change de
 * texte à chaque exécution : sans ce rappel, le réviseur retrancherait sans le savoir une question
 * déjà tranchée — et le motif d'alors est souvent la réponse d'aujourd'hui.
 */
async function showPrecedents(id, host) {
  let rows = [];
  try {
    rows = await api(`${SKILLS_BASE}/${encodeURIComponent(id)}/precedents`);
  }
  catch {
    return;
  }
  if (!rows?.length) return;
  const banner = el('div', 'banner stack');
  banner.setAttribute('role', 'note');
  banner.append(el('strong', null, rows.length === 1 ? 'Déjà tranchée sous ce titre ou ce texte'
    : `Déjà tranchée ${rows.length} fois sous ce titre ou ce texte`));
  rows.slice(0, 3).forEach((prior) => banner.append(el('span', null,
    `« ${prior.title} » ${PRECEDENT_VERBS[prior.status] || prior.status} ${prior.reviewedAt ? ago(prior.reviewedAt) : ''}`
    + `${prior.reviewedBy ? ` par ${prior.reviewedBy}` : ''}${prior.reviewReason ? ` — ${prior.reviewReason}` : ''}`)));
  host.append(banner);
}

function scopeLabel(entry) {
  if (entry.scope === 'INVARIANT') return 'Invariante — injectée dans toute conversation';
  const triggers = entry.triggers || [];
  return triggers.length ? `Domaine — sur : ${triggers.join(', ')}` : 'Domaine — sans déclencheur, toujours éligible';
}

// Un écart stable n'est pas « bon » : il dit que la compétence change le comportement, pas
// qu'elle l'améliore. D'où une pastille neutre, et l'avertissement réservé au confondu.
const READINGS = {
  CONFOUNDED: ['Écart confondu', 'WARNING'],
  NO_OBSERVED_EFFECT: ['Aucun effet observé', 'UNKNOWN'],
  STABLE_DIFFERENCE: ['Écart stable', 'INFO'],
};

/**
 * Un écart de comportement, jamais un verdict sur la réponse : la qualification dit seulement si
 * l'écart est lisible. Une réponse qui « a l'air meilleure » se lit dans les réponses dépliées.
 */
function probeSummary(probe, skillId) {
  const wrap = el('div', 'stack');
  const passes = probe.candidates.length;
  wrap.append(el('h4', 'drawer-sub',
    `Dernier rejeu${(probe.companions || []).length ? ' groupé' : ''} · ${passes} passe(s) de chaque côté · ${ago(probe.observedAt)} · ${probe.actor}`));
  wrap.append(definition('Demande', el('span', null, probe.request)));
  if (probe.provenance) {
    const prov = probe.provenance;
    const modelLabel = [prov.provider, prov.model].filter(Boolean).join(' / ');
    if (modelLabel) wrap.append(definition('Modèle du rejeu', el('span', 'mono', modelLabel)));
    if (prov.rootCause) wrap.append(definition('Cause racine visée', el('span', null, prov.rootCause)));
    if ((prov.predictedEffects || []).length) {
      wrap.append(definition('Effets prédits', el('span', null, prov.predictedEffects.join(' · '))));
    }
  }
  const blind = blindComparison(probe);
  if (blind) wrap.append(blind);
  // Absente sur un rejeu antérieur à la qualification : rien ne s'affiche plutôt qu'un défaut.
  if (probe.reading && READINGS[probe.reading.outcome]) {
    const [label, state] = READINGS[probe.reading.outcome];
    const reading = el('div', 'stack');
    reading.append(stateTag(state, label));
    probe.reading.reasons.forEach((reason) => reading.append(el('span', 'muted', reason)));
    wrap.append(definition('Lecture de l’écart', reading));
  }
  if (probe.contractResult) {
    const c = probe.contractResult;
    const contractBox = el('div', 'stack');
    const [contractState, contractLabel] = c.stableImprovement
      ? ['OK', 'Amélioration stable']
      : c.stableRegression
        ? ['ERROR', 'Régression stable']
        : ['INFO', 'Mesuré'];
    contractBox.append(stateTag(contractState, contractLabel));
    contractBox.append(el('span', 'muted',
      `Référence : ${c.referencesPassed}/${c.referenceTotal} · Candidate : ${c.candidatesPassed}/${c.candidateTotal}`));
    if (c.contract) contractBox.append(el('code', 'chip', c.contract));
    wrap.append(definition('Contrat déterministe', contractBox));
  }
  // Le contexte du prompt, connu avant toute exécution : ce que le modèle avait sous les yeux.
  if ((probe.companions || []).length) {
    wrap.append(definition('Rejouée avec', el('span', null, probe.companions.join(', '))));
  }
  if ((probe.evicted || []).length) {
    wrap.append(definition('Candidates évincées par un plafond', el('span', null, probe.evicted.join(', '))));
  }
  if ((probe.displaced || []).length) {
    wrap.append(definition('Approuvées écartées du prompt', el('span', null, probe.displaced.join(', '))));
  }
  const read = probe.candidates.filter((run) => (run.skillsRead || []).includes(skillId)).length;
  // Une candidate jamais lue n'a pas pu produire l'écart : le dire avant de le montrer.
  wrap.append(definition('Compétence lue', el('span', null, `${read} passe(s) sur ${passes}`)));
  wrap.append(definition('Outils ajoutés à chaque passe', el('span', 'mono', probe.toolsAdded.join(', ') || '—')));
  wrap.append(definition('Outils abandonnés à chaque passe', el('span', 'mono', probe.toolsDropped.join(', ') || '—')));
  if (probe.tools.length) {
    const list = el('ul', 'stack');
    probe.tools.forEach((tool) => list.append(el('li', 'mono',
      `${tool.tool} : ${tool.inReferences}/${probe.references.length} sans, ${tool.inCandidates}/${passes} avec`)));
    wrap.append(definition('Fréquence des outils', list));
  }
  const runs = el('details');
  // Ouvrir ce bloc révèle quel côté porte la compétence : il vient après la comparaison à l'aveugle.
  runs.append(el('summary', null, 'Les exécutions et leurs réponses, côtés révélés'));
  probe.references.forEach((run, index) => runs.append(runBlock(`Sans la compétence, passe ${index + 1}`, run)));
  probe.candidates.forEach((run, index) => runs.append(runBlock(`Avec la compétence, passe ${index + 1}`, run)));
  wrap.append(runs);
  return wrap;
}

const SIDE_LABELS = { with: 'avec la compétence', without: 'sans la compétence' };

/**
 * Les réponses de chaque passe, tirées au sort en A et B. Le côté ne s'affiche qu'après le choix,
 * et le choix ne se refait pas : changer d'avis une fois le côté connu, c'est retomber dans le
 * biais que la comparaison existe pour écarter. Rien n'est enregistré côté serveur.
 */
function blindComparison(probe) {
  const pairs = blindPairs(probe);
  if (!pairs.length) return null;
  const box = el('div', 'stack blind-review');
  box.append(el('h4', 'drawer-sub', 'Comparaison à l’aveugle'));
  box.append(el('p', 'muted',
    'Les deux réponses d’une même passe, dans un ordre tiré au sort. Choisir la meilleure révèle laquelle portait la compétence. Préférer celle sans la compétence est une réponse valable.'));
  const sides = [];
  const summary = el('p', 'blind-tally');
  pairs.forEach((pair) => {
    const item = el('div', 'stack blind-pair');
    item.append(el('strong', null, `Passe ${pair.pass}`));
    const labelA = el('span', 'muted', 'Réponse A');
    const labelB = el('span', 'muted', 'Réponse B');
    item.append(labelA, el('pre', 'dump', pair.a.answer), labelB, el('pre', 'dump', pair.b.answer));
    const actions = el('div', 'card-actions');
    const verdict = el('span', 'blind-verdict');
    const buttons = [['a', 'A est meilleure'], ['b', 'B est meilleure'], ['equal', 'Équivalentes']].map(([choice, text]) => {
      const button = el('button', 'ghost', text);
      button.type = 'button';
      button.dataset.choice = choice;
      button.addEventListener('click', () => {
        const side = preferredSide(pair, choice);
        sides.push(side);
        buttons.forEach((other) => { other.disabled = true; });
        labelA.textContent = `Réponse A — ${SIDE_LABELS[pair.a.side]}`;
        labelB.textContent = `Réponse B — ${SIDE_LABELS[pair.b.side]}`;
        verdict.textContent = side === EQUAL ? 'Jugées équivalentes.'
          : `Préférée : ${side === WITH ? SIDE_LABELS.with : SIDE_LABELS.without}.`;
        summary.textContent = tallyLine(tally(sides));
      });
      return button;
    });
    actions.append(...buttons, verdict);
    item.append(actions);
    box.append(item);
  });
  box.append(summary);
  return box;
}

function runBlock(label, run) {
  const block = el('div', 'stack');
  block.append(definition(label, el('span', null, runLine(run))));
  block.append(el('pre', 'dump muted', run.answer || '—'));
  return block;
}

function runLine(run) {
  if (run.error) return `Échec (${run.error})`;
  // Une mesure absente n'est jamais zéro : un fournisseur muet ne devient pas « 0 jeton ».
  const tokens = run.inputTokens == null && run.outputTokens == null
    ? 'jetons non rapportés'
    : `${run.inputTokens ?? '?'} jetons en entrée, ${run.outputTokens ?? '?'} en sortie`;
  return `${run.tools.length} appel(s) d’outil, ${run.failedCalls} en échec · ${tokens}`;
}

const PROBE_REPETITIONS = 3;

const SUGGESTION_SOURCES = {
  TASK: 'Pré-remplie avec l’objectif de la tâche vérifiée dont la procédure est issue.',
  REFUSALS: 'Pré-remplie avec les processus visés par les refus : ce sont les déclencheurs de la règle.',
};

async function probeSkill(row) {
  // Une suggestion indisponible ne bloque pas le rejeu : le réviseur écrit sa demande comme avant.
  let suggestion = null;
  try {
    suggestion = await api(`${SKILLS_BASE}/${encodeURIComponent(row.id)}/probe-suggestion`);
  }
  catch {
    suggestion = null;
  }
  const triggers = suggestion?.triggers?.length ? suggestion.triggers : (row.triggers || []);
  const { confirmed, reason, extra: contract } = await confirmAction({
    title: 'Rejouer une demande avec et sans cette compétence',
    accept: `Rejouer : ${row.title}`,
    lines: [
      ['Compétence', row.title],
      ['Exécution', `${PROBE_REPETITIONS} passes de chaque côté, soit ${PROBE_REPETITIONS * 2} appels au modèle en parallèle, sous l’allowlist d’outils de la configuration.`],
      ['Coût', 'Imputé au budget du locataire propriétaire.'],
      SUGGESTION_SOURCES[suggestion?.source] ? ['Demande', SUGGESTION_SOURCES[suggestion.source]] : null,
      // Une demande qui ne touche aucun déclencheur n'indexe même pas la candidate.
      row.scope !== 'INVARIANT' && triggers.length ? ['Déclencheurs', `La demande doit en citer un : ${triggers.join(', ')}`] : null,
    ],
    reasonLabel: 'Demande à rejouer (une question où la compétence devrait agir)',
    reasonRequired: true,
    reasonValue: suggestion?.request || '',
    extraField: {
      id: 'confirm-contract',
      label: 'Contrat déterministe (optionnel)',
      placeholder: 'ex. contains:verrou; regex:pid=\\d+',
      hint: 'Clauses vérifiables : contains:, not_contains:, regex:, json_keys:, manual: (séparées par « ; »).',
    },
  });
  if (!confirmed) return;
  try {
    const body = { request: reason, repetitions: PROBE_REPETITIONS };
    if (contract) body.contract = contract;
    await api(`${SKILLS_BASE}/${encodeURIComponent(row.id)}/probe`, { method: 'POST', body });
    toast('Rejeu terminé : l’écart est joint à la compétence.');
    await reviewQueue();
  }
  catch (error) {
    report(error);
  }
}

async function decideSkill(row, approve) {
  const confirmed = await confirmAction({
    title: approve ? 'Confirmer cette approbation' : 'Confirmer ce rejet',
    accept: approve ? `Approuver : ${row.title}` : `Rejeter : ${row.title}`,
    lines: [
      ['Compétence', row.title],
      ['Propriétaire', row.owner],
      ['Conséquence', approve
        ? 'Entre dans le contexte durable de ce locataire dès la prochaine conversation.'
        : 'Reste hors du prompt ; l’opérateur qui l’a proposée devra en tirer les conséquences.'],
    ],
  });
  if (!confirmed) return;
  try {
    await api(`${SKILLS_BASE}/${encodeURIComponent(row.id)}/${approve ? 'approve' : 'reject'}`,
      { method: 'POST', body: { reason: approve ? 'Approuvée depuis la console' : 'Rejetée depuis la console' } });
    toast(approve ? 'Compétence approuvée.' : 'Compétence rejetée.');
    await Promise.all([reviewQueue({ restoreFocus: true }), curation(), consolidation()]);
  }
  catch (error) {
    report(error);
  }
}

/* ── Curation ──────────────────────────────────────────────────────────── */

async function curation() {
  const host = $('#skills-curation');
  if (!host.firstChild) host.replaceChildren(el('div', 'state loading skeleton skeleton-kpis'));
  try {
    const data = await api(`${SKILLS_BASE}/curation`);
    host.replaceChildren(curationReport(data));
  }
  catch (error) {
    host.replaceChildren(el('p', 'state error', error.message));
  }
}

function curationReport(data) {
  const wrap = el('div', 'stack');

  const tiles = el('div', 'tiles');
  tiles.append(tile('Approuvées', data.approved));
  tiles.append(tile('Injectées', data.injected.length));
  tiles.append(tile('Conditionnelles', data.conditional.length));
  tiles.append(tile('En sommeil', data.dormant.length));
  tiles.append(tile('Jamais lues', data.unread.length));
  tiles.append(tile('Obsolètes', data.stale.length));
  tiles.append(tile('Caractères injectés', data.characters.toLocaleString('fr-FR')));
  const alwaysOn = data.alwaysOn;
  if (alwaysOn) {
    tiles.append(tile('Toujours présent',
      `${alwaysOn.total.toLocaleString('fr-FR')} / ${alwaysOn.budget.toLocaleString('fr-FR')}`));
  }
  wrap.append(tiles);
  // Signalé, jamais corrigé ici : alléger, c'est retirer ou réécrire une procédure qu'un humain a
  // approuvée, ou raccourcir la charte. Le détail dit où se trouve le poids.
  if (alwaysOn?.overBudget) {
    const warning = el('p', 'banner always-on-warning',
      `Le texte présent dans tout échange dépasse le budget : ${alwaysOn.total.toLocaleString('fr-FR')} caractères `
      + `pour ${alwaysOn.budget.toLocaleString('fr-FR')} (prompt système ${alwaysOn.systemPrompt.toLocaleString('fr-FR')}, `
      + `contexte durable ${alwaysOn.durable.toLocaleString('fr-FR')}). Chaque caractère y est payé à chaque échange ; `
      + 'une procédure de domaine à déclencheur ne coûte qu’à la demande.');
    warning.setAttribute('role', 'status');
    wrap.append(warning);
  }

  if ((data.unverifiedForModel || []).length) {
    const modelName = data.currentModel ? ` (${data.currentModel})` : '';
    wrap.append(digestGroup(
      `Non vérifiées sur le modèle actif${modelName} : aucun rejeu contrastif enregistré sur ce modèle`,
      data.unverifiedForModel, true));
  }
  if (data.dormant.length) {
    wrap.append(digestGroup('En sommeil : approuvées, mais au-delà du plafond d’injection', data.dormant, true));
  }
  if (data.unread.length) {
    wrap.append(digestGroup('Jamais lues : indexées, jamais ouvertes par l’agent depuis leur approbation', data.unread, true));
  }
  if (data.stale.length) {
    wrap.append(digestGroup('Obsolètes : non revues depuis longtemps', data.stale, true));
  }
  if (data.injected.length) {
    wrap.append(digestGroup('Injectées dans toute conversation', data.injected, false));
  }
  if (data.conditional.length) {
    wrap.append(digestGroup('Conditionnelles : injectées quand la demande touche un déclencheur', data.conditional, false));
  }
  if (data.duplicates.length) {
    wrap.append(duplicatesGroup(data.duplicates));
  }
  if (!data.dormant.length && !data.stale.length && !data.injected.length && !data.conditional.length) {
    wrap.append(empty('Aucune compétence approuvée.', 'La bibliothèque reste vide tant que personne n’en approuve.'));
  }
  return wrap;
}

function tile(label, value) {
  const node = el('div', 'tile');
  node.append(el('div', 'label', label), el('div', 'value', String(value)));
  return node;
}

function digestGroup(title, entries, retirable) {
  const group = el('div', 'stack');
  group.append(el('h3', 'drawer-sub', title));
  entries.forEach((entry) => group.append(digestRow(entry, retirable)));
  return group;
}

function digestRow(entry, retirable) {
  const row = el('div', 'confirm-row');
  row.append(el('span', 'label', entry.title));
  row.append(el('span', 'value muted',
    `${scopeLabel(entry)} · ${usageLabel(entry)} · approuvée par ${entry.reviewedBy} · ${ago(entry.reviewedAt)} · ${entry.characters.toLocaleString('fr-FR')} car.`));
  if (retirable) {
    const retire = el('button', 'ghost danger', 'Retirer');
    retire.type = 'button';
    retire.setAttribute('aria-label', `Retirer : ${entry.title}`);
    retire.addEventListener('click', () => busy(retire, () => retireSkill(entry)));
    row.append(retire);
  }
  return row;
}

/** Une invariante est injectée en entier : elle agit sans jamais être « lue », ne rien compter pour elle. */
function usageLabel(entry) {
  if (entry.scope === 'INVARIANT') return 'injectée en entier';
  if (!entry.reads) return 'jamais lue';
  return `lue ${entry.reads} fois, dernière ${ago(entry.lastReadAt)}`;
}

function duplicatesGroup(duplicates) {
  const group = el('div', 'stack');
  group.append(el('h3', 'drawer-sub', 'Doublons de titre'));
  duplicates.forEach((duplicate) => {
    const row = el('div', 'confirm-row');
    row.append(el('span', 'label', duplicate.title));
    row.append(el('span', 'value muted', `${duplicate.entries.length} compétences au même titre`));
    group.append(row);
  });
  return group;
}

/** Le curateur signale, un humain nommé retire — jamais l'inverse, et jamais sans motif. */
async function retireSkill(entry) {
  const { confirmed, reason } = await confirmAction({
    title: 'Confirmer le retrait',
    accept: `Retirer : ${entry.title}`,
    lines: [
      ['Compétence', entry.title],
      ['Conséquence', 'Sort du contexte de toutes les conversations suivantes de ce locataire.'],
    ],
    reasonLabel: 'Motif du retrait (conservé dans l’audit)',
    reasonRequired: true,
  });
  if (!confirmed) return;
  try {
    await api(`${SKILLS_BASE}/${encodeURIComponent(entry.id)}/retire`, { method: 'POST', body: { reason } });
    toast('Compétence retirée.');
    await Promise.all([curation(), consolidation()]);
  }
  catch (error) {
    report(error);
  }
}

/* ── Consolidation mémoire gouvernée ──────────────────────────────────── */

async function consolidation() {
  const host = $('#skills-consolidation');
  if (!host) return;
  if (!host.firstChild) host.replaceChildren(el('div', 'state loading skeleton skeleton-kpis'));
  try {
    const data = await api(`${SKILLS_BASE}/consolidation`);
    host.replaceChildren(consolidationReport(data));
  }
  catch (error) {
    if (error.status === 404) {
      host.replaceChildren(empty('Consolidation désactivée.',
        'Activez kex.agent.memory.enabled pour analyser la mémoire durable.'));
      return;
    }
    host.replaceChildren(el('p', 'state error', error.message));
  }
}

function consolidationReport(data) {
  const wrap = el('div', 'stack');
  const duplicates = data.quasiDuplicates || [];
  const staleAnchors = data.staleAnchors || [];
  const clusters = data.recurringIncidentClusters || [];
  const conflicts = data.factConflicts || [];
  const total = duplicates.length + staleAnchors.length + clusters.length + conflicts.length;

  const tiles = el('div', 'tiles');
  tiles.append(tile('Signaux détectés', total));
  tiles.append(tile('Quasi-doublons', duplicates.length));
  tiles.append(tile('Ancres MCP obsolètes', staleAnchors.length));
  tiles.append(tile('Grappes récurrentes', clusters.length));
  tiles.append(tile('Conflits de faits', conflicts.length));
  wrap.append(tiles);

  if (clusters.length) {
    const group = el('div', 'stack');
    group.append(el('h3', 'drawer-sub', 'Grappes d’incidents clos récurrents sans runbook'));
    const list = el('ul', 'stack');
    clusters.forEach((cluster) => {
      const item = el('li', 'confirm-row');
      item.append(el('span', 'label', cluster.alertName));
      const tools = (cluster.commonTools || []).length
        ? ` · outils : ${cluster.commonTools.join(', ')}` : '';
      const causes = (cluster.sampleRootCauses || []).length
        ? ` · causes : ${cluster.sampleRootCauses.join(' ; ')}` : '';
      item.append(el('span', 'value muted',
        `${cluster.incidentCount} incidents sur ${cluster.distinctInvestigations} investigations${tools}${causes}`));
      const draftBtn = el('button', 'primary', 'Créer brouillon PENDING');
      draftBtn.type = 'button';
      draftBtn.setAttribute('aria-label', `Créer brouillon PENDING : ${cluster.alertName}`);
      draftBtn.addEventListener('click', () => busy(draftBtn, () => draftConsolidatedRunbook(cluster)));
      item.append(draftBtn);
      list.append(item);
    });
    group.append(list);
    wrap.append(group);
  }

  if (duplicates.length) {
    const group = el('div', 'stack');
    group.append(el('h3', 'drawer-sub', 'Quasi-doublons de compétences approuvées'));
    const list = el('ul', 'stack');
    duplicates.forEach((dup) => {
      const item = el('li', 'confirm-row consolidation-row');
      const pct = Math.round((dup.similarity || 0) * 100);
      const leastUsed = (dup.firstReads || 0) <= (dup.secondReads || 0)
        ? { id: dup.firstId, title: dup.firstTitle, reads: dup.firstReads || 0 }
        : { id: dup.secondId, title: dup.secondTitle, reads: dup.secondReads || 0 };
      item.append(el('span', 'label', `${dup.firstTitle} ↔ ${dup.secondTitle}`));
      item.append(el('span', 'value muted',
        `similarité ${pct} % · lectures : ${dup.firstReads} / ${dup.secondReads}`));
      const details = el('details', 'consolidation-compare');
      details.append(el('summary', null, 'Comparer'));
      const cmp = el('div', 'stack');
      cmp.append(definition(dup.firstTitle, el('span', 'mono muted', `${dup.firstId} · ${dup.firstReads} lecture(s)`)));
      cmp.append(definition(dup.secondTitle, el('span', 'mono muted', `${dup.secondId} · ${dup.secondReads} lecture(s)`)));
      details.append(cmp);
      item.append(details);
      const retireBtn = el('button', 'ghost danger', 'Retirer la moins lue');
      retireBtn.type = 'button';
      retireBtn.setAttribute('aria-label', `Retirer la moins lue : ${leastUsed.title}`);
      retireBtn.addEventListener('click', () => busy(retireBtn, () => retireSkill(leastUsed)));
      item.append(retireBtn);
      list.append(item);
    });
    group.append(list);
    wrap.append(group);
  }

  if (staleAnchors.length) {
    const group = el('div', 'stack');
    group.append(el('h3', 'drawer-sub', 'Ancres d’outils MCP absentes du catalogue'));
    const list = el('ul', 'stack');
    staleAnchors.forEach((anchor) => {
      const item = el('li', 'confirm-row consolidation-row');
      item.append(el('span', 'label', anchor.skillTitle));
      const detail = el('span', 'value muted');
      detail.append(document.createTextNode('outils introuvables : '));
      (anchor.missingTools || []).forEach((tool, idx) => {
        if (idx > 0) detail.append(document.createTextNode(', '));
        detail.append(el('code', null, tool));
      });
      item.append(detail);
      const inspectLink = el('a', 'ghost', 'Inspecter MCP');
      inspectLink.href = '#/integrations';
      inspectLink.setAttribute('aria-label', `Inspecter les serveurs MCP pour : ${anchor.skillTitle}`);
      item.append(inspectLink);
      const retireBtn = el('button', 'ghost danger', 'Retirer');
      retireBtn.type = 'button';
      retireBtn.setAttribute('aria-label', `Retirer : ${anchor.skillTitle}`);
      retireBtn.addEventListener('click', () => busy(retireBtn, () => retireSkill({
        id: anchor.skillId, title: anchor.skillTitle,
      })));
      item.append(retireBtn);
      list.append(item);
    });
    group.append(list);
    wrap.append(group);
  }

  if (conflicts.length) {
    const group = el('div', 'stack');
    group.append(el('h3', 'drawer-sub', 'Conflits actifs dans les faits mémoire'));
    const list = el('ul', 'stack');
    conflicts.forEach((conflict) => {
      const item = el('li', 'confirm-row consolidation-row');
      const key = conflict.normalizedKey || conflict.existingId;
      item.append(el('span', 'label', key));
      item.append(el('span', 'value muted',
        `« ${conflict.previousValue} » ↔ « ${conflict.newValue} »`));
      const memoryLink = el('a', 'ghost', 'Voir dans Mémoire');
      memoryLink.href = `#/knowledge?memoryFilter=${encodeURIComponent(key)}`;
      memoryLink.setAttribute('aria-label', `Voir le conflit ${key} dans Mémoire`);
      item.append(memoryLink);
      list.append(item);
    });
    group.append(list);
    wrap.append(group);
  }

  if (!total) {
    wrap.append(empty('Aucun signal de consolidation.',
      'Aucun quasi-doublon, ancre MCP obsolète, grappe d’incidents sans runbook ni conflit actif détecté.'));
  }
  return wrap;
}

async function draftConsolidatedRunbook(cluster) {
  const { confirmed } = await confirmAction({
    title: 'Créer un brouillon de runbook en revue (PENDING)',
    accept: `Créer brouillon PENDING : ${cluster.alertName}`,
    lines: [
      ['Alerte', cluster.alertName],
      ['Preuve', `${cluster.incidentCount} incidents clos sur ${cluster.distinctInvestigations} investigations distinctes.`],
      ['Gouvernance', 'Le brouillon est créé en statut PENDING et devra être relu et approuvé manuellement.'],
    ],
  });
  if (!confirmed) return;
  try {
    await api(`${SKILLS_BASE}/consolidation/draft-runbook`, {
      method: 'POST', body: { alertName: cluster.alertName },
    });
    toast(`Brouillon PENDING créé pour ${cluster.alertName}.`);
    await Promise.all([reviewQueue({ restoreFocus: true }), consolidation()]);
  }
  catch (error) {
    report(error);
  }
}

/* ── Câblage ───────────────────────────────────────────────────────────── */

export function wire() {
  $('#charter-form').addEventListener('submit', saveCharter);
  $('#charter-history-toggle').addEventListener('click', toggleCharterHistory);
  const refreshConsolidation = $('#skills-consolidation-refresh');
  if (refreshConsolidation) {
    refreshConsolidation.addEventListener('click', () => busy(refreshConsolidation, consolidation));
  }
}
