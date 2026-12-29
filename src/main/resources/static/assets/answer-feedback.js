// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// « Utile / Pas utile » sous une réponse. Seuls partent l'avis, un motif choisi dans une liste et le
// modèle qui a répondu : ni la question, ni la réponse, ni qui a voté. Le serveur en fait un compteur.

import { api, busy, el, report } from './core.js';

export const REASONS = Object.freeze({
  WRONG_FIGURES: 'Chiffres faux', INCOMPLETE: 'Incomplète', OFF_TOPIC: 'Hors sujet', TOO_LONG: 'Trop longue', OTHER: 'Autre',
});

function choice(label, run, pressed) {
  const button = el('button', 'ghost compact', label);
  button.type = 'button';
  if (pressed !== undefined) button.setAttribute('aria-expanded', String(pressed));
  button.addEventListener('click', () => run(button));
  return button;
}

/**
 * @param {boolean} voted avis déjà donné : la réponse rejouée le dit au lieu de le redemander, un
 *        compteur ne sachant pas retirer un avis en double.
 */
export function offerFeedback(bar, { voted, endpoint, onVoted }) {
  if (bar.querySelector('.turn-feedback')) return;
  const box = el('span', 'turn-feedback');
  box.setAttribute('role', 'group');
  box.setAttribute('aria-label', 'Votre avis sur la réponse');
  const thank = () => {
    const done = el('span', 'hint', 'Avis enregistré');
    done.setAttribute('role', 'status');
    box.replaceChildren(done);
  };
  const send = (rating, reason) => (button) => busy(button, async () => {
    try {
      await api('/api/agent/chat/feedback', { method: 'POST', body: { rating, reason, endpoint } });
      thank();
      onVoted?.();
    } catch (error) {
      report(error);
    }
  });
  if (voted) thank();
  else {
    const askReason = (button) => {
      button.setAttribute('aria-expanded', 'true');
      const reasons = Object.entries(REASONS).map(([reason, label]) => choice(label, send('UNHELPFUL', reason)));
      box.replaceChildren(el('span', 'hint', 'Pourquoi ?'), ...reasons);
      reasons[0].focus();
    };
    box.append(choice('Utile', send('HELPFUL', null)), choice('Pas utile', askReason, false));
  }
  bar.append(box);
}
