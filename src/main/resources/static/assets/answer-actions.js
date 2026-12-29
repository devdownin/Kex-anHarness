// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Passer d'une réponse au suivi : la joindre à une alerte, ou ouvrir une investigation. Rien ne part sans
// que la personne ait relu ce qui sera écrit, et la note dit que le texte vient de l'agent : elle est
// signée de la personne, et sera relue par l'agent au prochain diagnostic.

import {
  api, busy, confirmAction, dismissDrawer, el, empty, errorState, featureEnabled, hasRole, loading, openDrawer, report, toast,
} from './core.js';

const NOTE_LIMIT = 2000;
const TITLE_LIMIT = 120;
const CUT = '\n… (réponse coupée, la suite est dans la conversation)';

function action(label, run) {
  const button = el('button', 'ghost compact', label);
  button.type = 'button';
  button.addEventListener('click', () => busy(button, run));
  return button;
}

/** Les deux gestes demandent d'être opérateur : sans ce rôle, un bouton ne mènerait qu'à un refus. */
export async function offerFollowUp(bar, question, answer, conversationId) {
  if (bar.dataset.followUp) return;
  bar.dataset.followUp = 'true';
  const [operator, investigations] = await Promise.all([hasRole('OPERATOR'), featureEnabled('investigations')]);
  if (!operator || !bar.isConnected) return;
  bar.append(action('Joindre à une alerte', () => attach(question, answer)));
  if (investigations) bar.append(action('Ouvrir une investigation', () => investigate(question, conversationId)));
}

export function noteFrom(question, answer) {
  const text = `Réponse de l’agent à « ${question.slice(0, 200)} » :\n${answer.trim()}`;
  return text.length <= NOTE_LIMIT ? text : text.slice(0, NOTE_LIMIT - CUT.length) + CUT;
}

async function attach(question, answer) {
  const body = el('div', 'stack');
  body.append(loading());
  openDrawer('Joindre à une alerte', body);
  try {
    const alerts = (await api('/api/agent/supervision/alerts')).filter((alert) => alert.handling?.episodeId);
    if (!alerts.length) {
      body.replaceChildren(empty('Aucune alerte en cours.', 'Une réponse se joint à une alerte active, dans son suivi.'));
      return;
    }
    body.replaceChildren(attachForm(alerts, noteFrom(question, answer)));
  } catch (error) {
    body.replaceChildren(errorState(error, () => attach(question, answer)));
  }
}

function attachForm(alerts, note) {
  const form = el('form', 'stack');
  form.id = 'attach-answer';
  const alertLabel = el('label', null, 'Alerte');
  const select = el('select');
  select.id = 'attach-alert';
  alertLabel.htmlFor = select.id;
  // Aucune n'est choisie d'avance : la première de la liste recevrait la note par simple inattention.
  if (alerts.length > 1) select.append(new Option('Choisir une alerte', ''));
  alerts.forEach((alert) => select.append(new Option(`${alert.processName} : ${alert.title}`, alert.handling.episodeId)));
  select.required = true;
  const noteLabel = el('label', null, 'Note, à relire avant de l’ajouter');
  const field = el('textarea');
  field.id = 'attach-note';
  field.rows = 12;
  field.maxLength = NOTE_LIMIT;
  field.required = true;
  field.value = note;
  noteLabel.htmlFor = field.id;
  const send = el('button', 'primary', 'Ajouter la note');
  send.type = 'submit';
  const row = el('div', 'row-end');
  row.append(send);
  form.append(alertLabel, select, noteLabel, field,
    el('p', 'hint', 'La note est signée de votre nom et visible de toute l’équipe dans le suivi de l’alerte.'), row);
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    if (!field.value.trim()) return;
    busy(send, async () => {
      try {
        await api(`/api/agent/supervision/alerts/episodes/${encodeURIComponent(select.value)}/notes`,
          { method: 'POST', body: { note: field.value.trim() } });
        dismissDrawer();
        toast('Réponse jointe au suivi de l’alerte');
      } catch (error) {
        report(error);
      }
    });
  });
  return form;
}

/**
 * Seule la question part, pas la réponse : une investigation cherche ses propres preuves, et la
 * conclusion de l'agent donnée d'avance orienterait ses hypothèses.
 */
async function investigate(question, conversationId) {
  const answer = await confirmAction({
    title: 'Ouvrir une investigation', accept: 'Ouvrir l’investigation',
    lines: [['Effet', 'Elle est créée sans être lancée : vous la démarrez depuis sa fiche.'],
      ['Transmis', 'Votre question seulement. La réponse de l’agent n’est pas reprise, pour ne pas orienter la recherche.']],
    extraField: { id: 'investigation-subject', label: 'Sujet', value: question.replace(/\s+/g, ' ').slice(0, TITLE_LIMIT) },
  });
  if (!answer.confirmed) return;
  if (!answer.extra) { toast('Une investigation demande un sujet', 'error'); return; }
  try {
    const opened = await api('/api/agent/investigations', { method: 'POST',
      body: { source: 'conversation', alert_name: answer.extra, scope: {}, alert: { conversation_id: conversationId } } });
    toast(opened.duplicate ? 'Une investigation est déjà ouverte sur ce sujet' : 'Investigation ouverte');
    location.hash = `#/investigations?investigation=${encodeURIComponent(opened.investigation.id)}`;
  } catch (error) {
    report(error);
  }
}
