// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import { $, el } from './core.js';
import { drawEvidence } from './user-evidence.js';
import { activity } from './user-experience.js';
import { presentedResponse } from './user-presentation.js';
const date = at => at && Number.isFinite(Date.parse(at)) ? new Date(at).toLocaleString('fr-FR') : 'Date non fournie';
// Trois fois la même phrase sans issue ne disait pas quoi faire ensuite : chaque groupe vide dit
// ce qui l'alimente, et mène au geste qui le remplit.
const EMPTY = {
  running: ['Aucune demande en cours de traitement.', 'Nouvelle demande', '#/new'],
  decisions: ['Rien n’attend votre réponse ou votre décision.', 'Voir les actions prêtes à l’emploi', '#/actions'],
  results: ['Aucun résultat à examiner pour l’instant.', 'Mes demandes', '#/requests'],
};
function emptyGroup(group) {
  const [text, label, href] = EMPTY[group];
  const p = el('p', 'muted empty-group', text + ' ');
  const link = el('a', null, label); link.href = href;
  p.append(link);
  return p;
}

export function drawWork({ identity, history, tasks, examined, historyState, taskState }) {
  $('#work-note').textContent = !identity ? 'Connectez-vous pour retrouver votre travail.' : 'Votre compte et votre espace uniquement. Ouvrir un élément ne lance aucune action.';
  $('#work-freshness').textContent = identity ? `Demandes : ${historyState}. Plans : ${taskState}.` : '';
  const groups = { running: [], decisions: [], results: [] };
  [...history].sort((a, b) => (Date.parse(b.updatedAt) || 0) - (Date.parse(a.updatedAt) || 0)).forEach(r => {
    const row = [r.title, '#/request/' + r.id, date(r.updatedAt)];
    if (r.status === 'RUNNING') groups.running.push([...row, 'Traitement en cours']);
    else if (r.status === 'NEEDS_INPUT') groups.decisions.push([...row, 'Votre réponse est nécessaire']);
    else groups.results.push([...row, examined.includes(`${r.id}:${r.updatedAt}`) ? 'Résultat examiné' : r.status === 'COMPLETE' ? 'Résultat à examiner' : r.status === 'PARTIAL' ? 'Résultat partiel à examiner' : 'Réception interrompue à examiner']);
  });
  tasks.forEach(t => {
    const row = [t.plan.objective, '#/approvals', date(t.updatedAt)];
    if (t.status === 'RUNNING') groups.running.push([...row, 'Plan en cours']);
    else if (['DRAFT', 'APPROVED', 'PAUSED', 'NEEDS_RECONCILIATION', 'FAILED'].includes(t.status)) groups.decisions.push([...row, t.status === 'DRAFT' ? 'Votre décision est attendue' : t.status === 'APPROVED' ? 'Plan approuvé, à lancer' : 'Plan à examiner']);
  });
  for (const [group, rows] of Object.entries(groups)) {
    const host = $('#work-' + group); host.replaceChildren();
    rows.slice(0, 6).forEach(([title, target, at, status]) => {
      const card = el('article', 'work-card'); const link = el('a', null, title); link.href = target;
      card.append(link, el('p', null, status), el('small', 'muted', at)); host.append(card);
    });
    if (!rows.length) host.append(identity ? emptyGroup(group) : el('p', 'muted', 'Votre travail apparaîtra après connexion.'));
    $('#work-' + group + '-count').textContent = `(${rows.length})`;
    if (rows.length > 6) host.append(el('p', 'muted', 'Les six premiers éléments sont affichés. Retrouvez la liste complète dans Mes demandes ou Plans à valider.'));
  }
}
export function drawRunActivity(request) {
  let status = request.status === 'NEEDS_INPUT' ? 'Votre réponse est attendue pour poursuivre.' : request.status === 'RUNNING' ? (request.answerStarted ? 'Argos Supervisor rédige votre réponse.' : 'Argos Supervisor analyse votre demande ; les premiers résultats sont attendus.') : 'Consultez le résultat et ses limites avant de poursuivre.';
  if (request.status === 'RUNNING' && request.runningTool) status += ' Consultation en cours : ' + request.runningTool + (request.runningProgress ? ' (' + request.runningProgress + ')' : '') + '.';
  else { const lastTool = request.tools?.at(-1); if (request.status === 'RUNNING' && lastTool) status += ' Dernière étape reçue : ' + activity(lastTool) + '.'; }
  $('#run-activity').textContent = status;
  $('#last-activity').textContent = 'Dernière activité reçue : ' + date(request.updatedAt);
  const silent = request.status === 'RUNNING' && Number.isFinite(Date.parse(request.updatedAt)) && Date.now() - Date.parse(request.updatedAt) >= 60000;
  $('#activity-delay').hidden = !silent;
  $('#activity-delay').textContent = silent ? 'Aucune nouvelle information reçue depuis au moins une minute. Le traitement peut continuer côté serveur. Actualisez le suivi ; ne relancez pas la même action sans vérifier son état.' : '';
}
export function resultSections(host, answer) {
  const parsed = presentedResponse(answer);
  if (parsed?.kind === 'clarification') return;
  const conclusion = parsed?.decision?.situation || (typeof parsed?.conclusion === 'string' && parsed.conclusion.trim()) || parsed?.observations || answer?.text || 'Aucune conclusion disponible.';
  host.append(el('h3', null, 'Situation'));
  drawEvidence(host, conclusion.length > 500 ? conclusion.slice(0, 500) + '…' : conclusion, answer?.sources);
  host.append(el('h3', null, 'Impact'), el('div', 'answer', parsed?.decision?.impact || 'Impact non précisé dans la réponse.'));
  host.append(el('h3', null, 'Action proposée'), el('div', 'answer', parsed?.decision?.action || parsed?.nextAction || 'Vérifier les éléments disponibles avant de poursuivre.'));
  host.append(el('h3', null, 'À vérifier'), el('div', 'answer', parsed?.decision?.verify || parsed?.uncertainties || 'Les limites ne sont pas structurées : examinez les preuves avant de conclure.'));
  const sourceDetails = el('details'); sourceDetails.append(el('summary', null, 'Sources')); host.append(sourceDetails);
  if (answer?.sources?.length) answer.sources.forEach(s => {
    const source = el('details'); source.append(el('summary', null, `${s.source || s.id || 'Source sans nom'} · ${date(s.observedAt)}`), el('pre', null, s.excerpt || 'Extrait non fourni')); sourceDetails.append(source);
  });
  else sourceDetails.append(el('p', null, 'Aucune source consultable fournie pour cette réponse.'));

}
