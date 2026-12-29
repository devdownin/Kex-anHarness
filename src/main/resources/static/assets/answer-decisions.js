// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Une réponse parle d'un processus dont une décision attend : le dire, avec le lien. On n'approuve pas
// d'ici : la fiche montre l'appel exact et son risque, que la conversation ne montre pas.

import { api, el, hasRole } from './core.js';
import { CAPABILITIES } from './vocabulary.js';

const SHOWN = 3;
const folded = (text) => String(text ?? '').normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();

/** Le nom entier, pas un morceau de mot : « Commande » n'est pas « Commandes fournisseurs ». */
export function names(text, name) {
  const wanted = folded(name).trim();
  if (wanted.length < 3) return false;
  const pattern = wanted.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return new RegExp(`(?<![\\p{L}\\p{N}_-])${pattern}(?![\\p{L}\\p{N}_-])`, 'u').test(folded(text));
}

export function concerned(decisions, text) {
  return (Array.isArray(decisions) ? decisions : [])
    .filter((decision) => decision?.id && (names(text, decision.processName) || names(text, decision.processId)));
}

/** Seule la dernière réponse porte ces liens : l'attente se lit maintenant, pas au moment d'un ancien échange. */
export async function offerPendingDecisions(turn, exchange) {
  if (!await hasRole('OPERATOR')) return;
  let pending;
  try {
    pending = await api('/api/agent/supervision/decisions/pending');
  } catch {
    // Supervision éteinte ou illisible : la réponse n'en dépend pas, et ne prétend rien.
    return;
  }
  const found = concerned(pending, exchange);
  if (!found.length || !turn.isConnected) return;
  turn.parentElement.querySelectorAll('.turn-decisions').forEach((node) => node.remove());
  const box = el('div', 'turn-decisions');
  found.slice(0, SHOWN).forEach((decision) => {
    const line = el('p', null, `Décision en attente sur ${decision.processName || decision.processId} : ${
      CAPABILITIES[decision.capability] || decision.capability}. `);
    const link = el('a', null, 'Examiner la décision');
    link.href = `#/decisions?decision=${encodeURIComponent(decision.id)}`;
    line.append(link);
    box.append(line);
  });
  if (found.length > SHOWN) {
    const more = el('a', null, `Voir les ${found.length} décisions en attente`);
    more.href = '#/decisions';
    box.append(more);
  }
  (turn.querySelector('.turn-surfaces') ?? turn.querySelector('.bubble')).after(box);
}
