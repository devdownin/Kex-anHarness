// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// « Second avis » sous une réponse : un autre modèle la relit, au clic seulement — c'est un appel de
// plus, compté dans le budget. Il ne voit que l'échange et les résultats d'outils affichés ici, et ne
// lance aucun outil : l'avis juge si la réponse en découle, pas si le cluster est bien dans cet état.

import { busy, el, featureApi, featureEnabled, report } from './core.js';

const VERDICTS = Object.freeze({
  ACCORD: 'D’accord avec la réponse', RESERVES: 'Des réserves', DESACCORD: 'En désaccord avec la réponse',
});
const MAX_EVIDENCE = 50;

/** Qui a relu, dit sans laisser croire à un regard neuf quand c'est le même modèle. */
export function reviewer(opinion) {
  const model = opinion.model ? ` (${opinion.model})` : '';
  if (opinion.sameModel === true) return `Relu par le même modèle${model} : aucun autre n’est configuré pour ce rôle`;
  if (opinion.sameModel === false) return `Relu par un autre modèle${model}`;
  return `Relu par un modèle${model} ; rien ne dit s’il diffère de celui qui a répondu`;
}

export function evidenceOf(tools) {
  return (tools || []).filter((call) => call?.tool).slice(-MAX_EVIDENCE)
    .map(({ tool, observedAt, result }) => ({ tool, observedAt: observedAt ?? null, result: result ?? null }));
}

function render(turn, opinion) {
  turn.querySelector('.turn-opinion')?.remove();
  const box = el('section', 'turn-opinion');
  box.setAttribute('aria-label', 'Second avis');
  box.setAttribute('role', 'status');
  box.append(el('strong', `opinion-${opinion.verdict.toLowerCase()}`, `Second avis : ${VERDICTS[opinion.verdict]}`));
  if (opinion.summary) box.append(el('p', null, opinion.summary));
  if (opinion.points?.length) {
    const list = el('ul');
    list.append(...opinion.points.map((point) => el('li', null, point)));
    box.append(list);
  }
  box.append(el('p', 'hint', `${reviewer(opinion)}. Il n’a lancé aucun outil : à vérifier avant d’agir.`));
  turn.querySelector('.turn-actions').after(box);
}

/**
 * @param {object} saved le tour : `tools`, `routing`, `opinion` s'il a déjà été relu
 * @param {(opinion: object) => void} onOpinion garde l'avis avec la réponse
 */
export async function offerOpinion(turn, bar, { question, answer, saved, onOpinion }) {
  if (bar.dataset.opinion) return;
  bar.dataset.opinion = 'true';
  if (VERDICTS[saved.opinion?.verdict]) {
    render(turn, saved.opinion);
    return;
  }
  if (!await featureEnabled('secondOpinion') || !bar.isConnected) return;
  const button = el('button', 'ghost compact turn-ask-opinion', 'Second avis');
  button.type = 'button';
  button.title = 'Fait relire cette réponse par un autre modèle, sans relancer d’outil';
  button.addEventListener('click', () => busy(button, async () => {
    try {
      const opinion = await featureApi('secondOpinion', '/api/agent/chat/second-opinion', {
        method: 'POST',
        body: { question: question.slice(0, 32_000), answer: answer.slice(0, 200_000), evidence: evidenceOf(saved.tools),
          endpoint: saved.routing?.endpoint ?? null },
      });
      if (!VERDICTS[opinion?.verdict]) throw new Error(opinion?.reason || 'Aucun avis rendu');
      render(turn, opinion);
      button.remove();
      onOpinion?.(opinion);
    } catch (error) {
      report(error);
    }
  }));
  bar.append(button);
}
