// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import { $, api, el } from './core.js';

const BASE = '/api/agent/workspace/missions';

export const STAGE_STEPS = [
  { key: 'FRAMED', label: 'Cadrage' },
  { key: 'COLLECTING', label: 'Collecte autorisée' },
  { key: 'READY_FOR_REVIEW', label: 'Vérification' },
  { key: 'VERIFIED', label: 'Validée' },
];

export function stageIndex(stage) {
  const idx = STAGE_STEPS.findIndex((s) => s.key === stage);
  return idx >= 0 ? idx : 0;
}

export function formatCriteriaSummary(evaluation) {
  if (!evaluation || !Array.isArray(evaluation.criteria) || !evaluation.criteria.length) {
    return 'Aucun critère évalué';
  }
  return `${evaluation.satisfiedCount ?? 0} / ${evaluation.totalCount ?? evaluation.criteria.length} critères vérifiés`;
}

function renderPrompt(template, subject) {
  return String(template?.promptTemplate || '').replace('%s', subject.trim());
}

export function userMissions({ hasIdentity, onPreparePrompt }) {
  let selectedTemplate = null;
  let pendingMissionId = null;
  let catalogRows = [];
  let version = 0;

  function setNote(text) {
    const note = $('#missions-note');
    if (note) note.textContent = text || '';
  }

  function clear() {
    version++;
    selectedTemplate = null;
    pendingMissionId = null;
    catalogRows = [];
    $('#mission-badges')?.replaceChildren();
    $('#mission-catalog')?.replaceChildren();
    $('#mission-list')?.replaceChildren();
    const stats = $('#mission-team-stats');
    if (stats) stats.textContent = '';
    setNote(hasIdentity() ? '' : 'Connectez-vous pour suivre vos missions guidées et les badges de votre espace.');
  }

  function renderCatalog(templates) {
    const host = $('#mission-catalog');
    if (!host) return;
    host.replaceChildren();
    if (!templates.length) {
      host.append(el('p', 'muted', 'Catalogue de missions indisponible.'));
      return;
    }
    templates.forEach((tpl) => {
      const card = el('article', 'favorite-card');
      card.append(
        el('small', 'muted', tpl.category || 'Mission'),
        el('strong', null, tpl.title),
        el('p', 'muted', tpl.summary),
      );
      const evidenceList = el('ul', 'mission-criteria');
      (tpl.expectedEvidence || []).forEach((item) => evidenceList.append(el('li', 'muted', `Preuve attendue : ${item}`)));
      card.append(evidenceList);

      const startBtn = el('button', 'primary', 'Démarrer cette mission');
      startBtn.type = 'button';
      startBtn.disabled = !hasIdentity();
      startBtn.addEventListener('click', () => openStartDialog(tpl));
      card.append(startBtn);
      host.append(card);
    });
  }

  function renderBadges(summary) {
    const host = $('#mission-badges');
    const stats = $('#mission-team-stats');
    if (!host) return;
    host.replaceChildren();
    if (!summary) {
      if (stats) stats.textContent = '';
      host.append(el('p', 'muted', hasIdentity()
        ? 'Aucun récapitulatif disponible pour le moment.'
        : 'Connectez-vous pour afficher les badges collectifs de votre espace.'));
      return;
    }
    if (stats) {
      stats.textContent = `Espace « ${summary.tenant} » : ${summary.verifiedCount} mission(s) validée(s), ${summary.activeCount} en cours.`;
    }
    (summary.badges || []).forEach((badge) => {
      const card = el('article', badge.earned ? 'favorite-card badge-card earned' : 'favorite-card badge-card');
      card.append(
        el('strong', null, `${badge.earned ? '✓ ' : '○ '}${badge.title}`),
        el('span', 'muted', badge.description),
        el('small', 'muted', badge.earned
          ? `Acquis${badge.evidence ? ` · ${badge.evidence}` : ''}`
          : badge.evidence || 'À débloquer par validation humaine'),
      );
      host.append(card);
    });
  }

  function renderMissions(list) {
    const host = $('#mission-list');
    if (!host) return;
    host.replaceChildren();
    if (!list?.length) {
      host.append(el('p', 'muted', hasIdentity()
        ? 'Aucune mission démarrée dans cet espace. Choisissez l’un des trois parcours ci-dessus.'
        : 'Connectez-vous pour retrouver les missions de votre espace.'));
      return;
    }
    list.forEach((mission) => host.append(missionCard(mission)));
  }

  function missionCard(mission) {
    const card = el('article', 'panel');
    card.append(
      el('h3', null, `${mission.templateTitle} · ${mission.subject}`),
      el('p', 'muted', `Par ${mission.actor} · ${formatCriteriaSummary(mission.evaluation)}`),
    );

    const steps = el('ol', 'mission-steps');
    const activeIdx = stageIndex(mission.stage);
    STAGE_STEPS.forEach((step, idx) => {
      const item = el('li', 'mission-step');
      if (idx < activeIdx || (mission.stage === 'VERIFIED' && idx === activeIdx)) item.classList.add('done');
      else if (idx === activeIdx) {
        item.classList.add('current');
        item.setAttribute('aria-current', 'step');
      }
      item.textContent = step.label;
      steps.append(item);
    });
    card.append(steps);

    const criteriaList = el('ul', 'mission-criteria');
    (mission.evaluation?.criteria || []).forEach((criterion) => {
      const li = el('li');
      li.append(
        el('strong', null, `${criterion.satisfied ? '✓' : '○'} ${criterion.label}`),
        el('span', 'muted', ` — ${criterion.detail}`),
      );
      criteriaList.append(li);
    });
    card.append(criteriaList);

    const actions = el('div', 'row');
    if (mission.requestId) {
      const link = el('a', null, 'Consulter la demande liée');
      link.href = '#/requests';
      link.addEventListener('click', () => { pendingMissionId = null; });
      actions.append(link);
    } else if (mission.stage === 'FRAMED') {
      const prepBtn = el('button', null, 'Préparer la demande');
      prepBtn.type = 'button';
      prepBtn.addEventListener('click', () => {
        const tpl = catalogRows.find((t) => t.id === mission.templateId);
        if (!tpl) return;
        pendingMissionId = mission.id;
        onPreparePrompt({ mission, prompt: renderPrompt(tpl, mission.subject) });
      });
      actions.append(prepBtn);
    }
    if (actions.childNodes.length) card.append(actions);

    if (mission.stage === 'READY_FOR_REVIEW' && mission.evaluation?.eligible) {
      const form = el('form', 'stack');
      const noteInput = el('input');
      noteInput.type = 'text';
      noteInput.maxLength = 1000;
      noteInput.placeholder = 'Note de vérification humaine (facultative)';
      noteInput.setAttribute('aria-label', `Note de vérification pour ${mission.subject}`);
      const submit = el('button', 'primary', 'Valider le diagnostic');
      submit.type = 'submit';
      const err = el('p', 'error');
      err.setAttribute('role', 'alert');
      form.addEventListener('submit', async (event) => {
        event.preventDefault();
        submit.disabled = true;
        err.textContent = '';
        try {
          await api(`${BASE}/${encodeURIComponent(mission.id)}/verify`, {
            method: 'POST',
            body: { note: noteInput.value.trim() || null },
          });
          setNote('Mission validée et inscrite à l’audit.');
          await refresh();
        } catch (error) {
          err.textContent = error.message || 'Validation impossible pour le moment.';
          submit.disabled = false;
        }
      });
      form.append(noteInput, submit, err);
      card.append(form);
    } else if (mission.stage === 'VERIFIED' && mission.verificationNote) {
      card.append(el('p', 'muted', `Note de validation : ${mission.verificationNote}`));
    }
    return card;
  }

  function openStartDialog(template) {
    const dialog = $('#mission-start-dialog');
    if (!dialog) return;
    selectedTemplate = template;
    $('#mission-start-title').textContent = template.title;
    $('#mission-start-summary').textContent = template.summary;
    $('#mission-subject').value = '';
    $('#mission-start-error').textContent = '';
    dialog.showModal();
    $('#mission-subject').focus();
  }

  async function refresh() {
    const currentVersion = ++version;
    try {
      const catalog = await api(`${BASE}/catalog`);
      if (currentVersion !== version) return;
      catalogRows = catalog;
      renderCatalog(catalog);
    } catch (error) {
      if (currentVersion !== version) return;
      setNote(error.status === 404
        ? 'Les missions guidées ne sont pas activées sur cette version du serveur.'
        : 'Impossible de charger les missions pour le moment.');
      return;
    }

    if (!hasIdentity()) {
      renderBadges(null);
      renderMissions([]);
      return;
    }
    try {
      const summary = await api(BASE);
      if (currentVersion !== version) return;
      setNote('');
      renderBadges(summary);
      renderMissions(summary.missions || []);
    } catch (error) {
      if (currentVersion !== version) return;
      setNote(error.status === 404
        ? 'Les missions guidées ne sont pas activées sur cette version du serveur.'
        : 'Impossible de charger les missions de votre espace.');
    }
  }

  async function onRequestCreated(requestId) {
    if (!pendingMissionId || !requestId || !hasIdentity()) return;
    const targetMission = pendingMissionId;
    pendingMissionId = null;
    try {
      await api(`${BASE}/${encodeURIComponent(targetMission)}/attach`, {
        method: 'POST',
        body: { requestId },
      });
    } catch {
      /* Sans bloquer le flux de demande si l'endpoint est absent */
    }
  }

  $('#refresh-missions')?.addEventListener('click', refresh);
  $('#mission-start-cancel')?.addEventListener('click', () => $('#mission-start-dialog')?.close());
  $('#mission-start-form')?.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!selectedTemplate) return;
    const submit = $('#mission-start-submit');
    const errorNode = $('#mission-start-error');
    const subject = $('#mission-subject').value.trim();
    if (!subject) return;
    submit.disabled = true;
    errorNode.textContent = '';
    try {
      const mission = await api(BASE, {
        method: 'POST',
        body: { templateId: selectedTemplate.id, subject },
      });
      pendingMissionId = mission.id;
      const tpl = selectedTemplate;
      $('#mission-start-dialog').close();
      onPreparePrompt({ mission, prompt: renderPrompt(tpl, subject) });
    } catch (error) {
      errorNode.textContent = error.message || 'Impossible de préparer cette mission.';
    } finally {
      submit.disabled = false;
    }
  });

  return { refresh, onRequestCreated, clear };
}
