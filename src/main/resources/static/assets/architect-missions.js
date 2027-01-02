// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Les missions d'architecture dans l'espace utilisateur : l'agent pilote Argos Architect étape par étape.
// L'encart n'apparaît qu'à qui peut lancer (OPERATOR, ADMIN) et si les missions sont activées.
import { $, api, el } from './core.js';

const BASE = '/api/agent/architect/missions';
const EVERY_MS = 5000;

const STATUS = { RUNNING: 'En cours', DONE: 'Terminée', STOPPED: 'Arrêtée', FAILED: 'En échec' };

const dollars = (value) => `${value.toLocaleString('fr-FR', { minimumFractionDigits: 2, maximumFractionDigits: 2 })} $`;

/** Ce que la mission a coûté. Un coût que personne n'a communiqué se dit, il ne s'affiche pas à zéro. */
export function spendingText(spending) {
  if (!spending?.calls) return 'Aucun appel au modèle pour l’instant.';
  const calls = `${spending.calls} appel${spending.calls > 1 ? 's' : ''} au modèle`;
  const tokens = spending.calls_without_tokens === spending.calls ? 'jetons inconnus' : `${spending.tokens.toLocaleString('fr-FR')} jetons${spending.calls_without_tokens ? ' au moins' : ''}`;
  const cost = typeof spending.cost_usd === 'number' ? `${dollars(spending.cost_usd)} sur ${dollars(spending.limit_usd)}`
    : spending.known_cost_usd > 0 ? `au moins ${dollars(spending.known_cost_usd)} sur ${dollars(spending.limit_usd)}` : `coût inconnu, aucun tarif configuré : arrêt à ${(spending.limit_tokens || 0).toLocaleString('fr-FR')} jetons`;
  return `${calls}, ${tokens}, ${cost}.`;
}

/** Les lignes d'avancement qu'Argos Architect a rendues ; une étape non commencée n'a pas de ligne. */
export function progressLines(progress) {
  const lines = [];
  if (progress?.reading) lines.push(`Code expliqué : ${progress.reading} sujets`);
  if (progress?.audit) lines.push(`Constats relus : ${progress.audit.findings_examined} ; exigences à chercher : ${progress.audit.requirements_left}`);
  const aside = progress?.set_aside?.length || 0;
  if (aside) lines.push(`Mis de côté : ${aside}, avec la raison dans mission.md`);
  const alerts = Array.isArray(progress?.arch_diff_alerts) ? progress.arch_diff_alerts : [];
  if (alerts.length) {
    lines.push(`Alertes ARCH-DIFF (${alerts.length}) : ${alerts.map((a) => a.message || a.code).filter(Boolean).join(' · ')}`);
  }
  return lines;
}

export function missionTitle(mission) {
  const name = String(mission.source || '').replace(/\/+$/, '').split('/').pop().replace(/\.git$/, '') || mission.source;
  return `${name} · ${STATUS[mission.status] || mission.status}`;
}

export function architectMissions({ onMissions, renderSurface } = {}) {
  let version = 0;
  let timer = null;

  const note = (text) => { $('#architect-mission-note').textContent = text || ''; };

  function card(mission) {
    const box = el('article', 'panel');
    box.dataset.status = mission.status;
    box.append(el('h3', null, missionTitle(mission)));
    if (mission.status === 'RUNNING') box.append(el('p', null, `${mission.phase || 'Démarrage'}${mission.title ? ` : ${mission.title}` : ''}`));
    if (mission.message) box.append(el('p', null, mission.message));
    const list = el('ul');
    progressLines(mission.progress).forEach((line) => list.append(el('li', null, line)));
    if (list.childElementCount) box.append(list);
    if (mission.progress?.arch_diff_surface && typeof renderSurface === 'function') {
      const rendered = renderSurface(mission.progress.arch_diff_surface);
      if (rendered?.node) box.append(rendered.node);
    }
    box.append(el('p', 'muted', spendingText(mission.progress?.spending)), el('p', 'muted', `Dossier : ${mission.outputDir} · lancée par ${mission.actor}`));
    const action = el('button', null, mission.status === 'RUNNING' ? 'Arrêter après cette étape' : mission.status === 'DONE' ? 'Refaire une passe' : 'Reprendre');
    action.type = 'button';
    action.addEventListener('click', async () => {
      action.disabled = true;
      try {
        if (mission.status === 'RUNNING') { await api(`${BASE}/${mission.id}/stop`, { method: 'POST' }); note('Arrêt demandé : l’étape en cours se termine.'); }
        else await launch({ source: mission.source, outputDir: mission.outputDir });
      } catch (error) { note(error.message); }
      refresh();
    });
    box.append(action);
    return box;
  }

  const launch = (body) => api(BASE, { method: 'POST', body });

  async function refresh() {
    clearTimeout(timer);
    const mine = version;
    let rows;
    try { rows = await api(BASE); }
    catch (error) {
      if (mine !== version) return;
      // 404 : missions désactivées. Toute autre panne se dit, sans faire disparaître ce qui est affiché.
      if (error.status === 404) $('#architect-missions').hidden = true;
      else { note(`Suivi indisponible : ${error.message}`); timer = setTimeout(refresh, EVERY_MS); }
      return;
    }
    if (mine !== version) return;
    $('#architect-missions').hidden = false;
    $('#architect-mission-list').replaceChildren(...rows.map(card));
    onMissions?.(rows);
    if (rows.some((m) => m.status === 'RUNNING')) timer = setTimeout(refresh, EVERY_MS);
  }

  $('#architect-mission-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const submit = $('#architect-mission-start');
    submit.disabled = true;
    note('');
    try {
      await launch({ source: $('#architect-mission-source').value.trim(), outputDir: $('#architect-mission-output').value.trim(),
        depth: $('#architect-mission-depth').value, budgetUsd: Number($('#architect-mission-budget').value) });
    } catch (error) { note(error.message); }
    submit.disabled = false;
    refresh();
  });

  return {
    reset(roles) {
      version++;
      clearTimeout(timer);
      $('#architect-missions').hidden = true;
      $('#architect-mission-list').replaceChildren();
      note('');
      if ((roles || []).some((role) => ['OPERATOR', 'ADMIN'].includes(role))) refresh();
    },
  };
}
