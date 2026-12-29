// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Le suivi humain d'une alerte : qui s'en occupe, ce qui a été dit, à qui le relais est proposé.

import {
  ageText, api, busy, confirmAction, currentIdentity, el, empty, errorState, loading, report, stamp, stateTag, toast,
} from './core.js';

const EPISODES = '/api/agent/supervision/alerts/episodes';

const STATUS = {
  ACTIVE: ['WARNING', 'Active'],
  // Ni active ni résolue : dire « résolue » conclurait d'un relevé qui n'a pas pu conclure.
  UNCONFIRMED: ['UNKNOWN', 'Non confirmée'],
  RESOLVED: ['OK', 'Résolue'],
  WITHDRAWN: ['UNKNOWN', 'Processus retiré'],
};
export const statusTag = (episode) => stateTag(...(STATUS[episode.status] || ['UNKNOWN', episode.status]));
export const isOpen = (episode) => episode.status === 'ACTIVE' || episode.status === 'UNCONFIRMED';

let me = null;
/** À appeler avant de dessiner : « vous » plutôt que son propre identifiant technique. */
export async function loadIdentity() {
  me = (await currentIdentity())?.name || null;
}

const person = (name) => (name && name === me ? 'vous' : name);

/** Le même résumé partout : liste, fiche, incident. Rien quand personne ne s'en occupe et que rien n'est dit. */
export function followUpLine(handling) {
  if (!handling) return null;
  const { owner, pendingHandover: relay, lastNote } = handling;
  if (!owner && !relay && !lastNote) return null;
  const line = el('p', 'follow-up-line');
  if (owner) line.append(el('span', 'follow-up-owner', `Suivie par ${person(owner)}`));
  else if (relay) {
    line.append(el('span', 'follow-up-owner waiting',
      relay.recipient ? `Relais proposé à ${person(relay.recipient)} par ${person(relay.actor)}` : `Relais laissé par ${person(relay.actor)}, à reprendre`));
  }
  if (lastNote?.text) line.append(el('span', 'muted', `« ${lastNote.text} » — ${person(lastNote.actor)}`));
  return line;
}

/** Pour le contexte donné à l'agent : il ne doit pas proposer ce que quelqu'un fait déjà. */
export function followUpContext(handling) {
  if (!handling) return null;
  const owner = handling.owner ? `Suivie par ${handling.owner}.` : '';
  const note = handling.lastNote?.text ? `Dernière note de ${handling.lastNote.actor} : ${handling.lastNote.text}` : '';
  return [owner, note].filter(Boolean).join(' ') || null;
}

async function send(episodeId, verb, body, message, changed) {
  try {
    await api(`${EPISODES}/${encodeURIComponent(episodeId)}/${verb}`, { method: 'POST', body });
    toast(message);
  } catch (error) {
    report(error);
  }
  // Même refusée : un refus veut dire que l'écran montrait un responsable qui n'est plus le bon.
  await changed();
}

function button(className, label, title, action) {
  const node = el('button', className, label);
  node.type = 'button';
  node.setAttribute('aria-label', `${label} : ${title}`);
  node.addEventListener('click', () => busy(node, action));
  return node;
}

/** Un clic, sans confirmation : prendre une alerte ne touche à aucun système et se rend aussitôt. */
export function takeButton({ episodeId, title, owner, className = 'ghost' }, changed) {
  if (!episodeId || (owner && owner === me)) return null;
  if (!owner) {
    return button(className, 'Je m’en occupe', title,
      () => send(episodeId, 'take', {}, 'Alerte prise en charge', changed));
  }
  return button(className, 'Reprendre', title, async () => {
    const answer = await confirmAction({ title: 'Reprendre cette alerte', accept: `Reprendre à ${owner}`,
      lines: [['Alerte', title], ['Suivie par', owner]], reasonLabel: 'Note (facultative)' });
    if (answer.confirmed) {
      await send(episodeId, 'take', { expectedOwner: owner, note: answer.reason }, `Alerte reprise à ${owner}`, changed);
    }
  });
}

/** Le suivi complet d'un épisode, dans un panneau : gestes possibles puis journal. */
export function followUpPanel(episodeId, changed) {
  const host = el('div', 'follow-up');
  const load = async () => {
    try {
      const [episode] = await Promise.all([api(`${EPISODES}/${encodeURIComponent(episodeId)}`), loadIdentity()]);
      host.replaceChildren(draw(episode, async () => { await Promise.all([load(), changed()]); }));
    } catch (error) {
      host.replaceChildren(errorState(error, load));
    }
  };
  host.append(loading());
  load();
  return host;
}

function draw(episode, changed) {
  const wrap = el('div');
  const head = el('div', 'follow-up-head');
  head.append(statusTag(episode), el('strong', null,
    episode.owner ? `Suivie par ${person(episode.owner)}` : 'Personne ne s’en occupe'));
  wrap.append(head);
  if (episode.statusReason) wrap.append(el('p', 'hint', `${episode.statusReason} (${stamp(episode.statusAt)})`));

  const actions = el('div', 'row-end');
  if (isOpen(episode)) {
    const take = takeButton({ episodeId: episode.id, title: episode.title, owner: episode.owner, className: 'primary' }, changed);
    if (take) actions.append(take);
    if (episode.owner && episode.owner === me) {
      actions.append(button('ghost', 'Passer le relais', episode.title, () => handOver(episode, changed)));
    }
  }
  actions.append(button('ghost', 'Ajouter une note', episode.title, () => addNote(episode, changed)));
  wrap.append(actions);

  if (!episode.notes.length) {
    wrap.append(empty('Aucun suivi pour l’instant.'));
    return wrap;
  }
  const journal = el('ol', 'follow-up-journal');
  episode.notes.forEach((note) => {
    const item = el('li');
    const label = { TAKEN: 'prise en charge', NOTE: 'note',
      HANDOVER: note.recipient ? `relais proposé à ${person(note.recipient)}` : 'relais laissé à l’équipe' }[note.kind] || note.kind;
    item.append(el('strong', null, note.actor === me ? 'Vous' : note.actor), el('span', null, ` · ${label}`),
      ageText('muted', note.at, ' · '));
    if (note.text) item.append(el('p', null, note.text));
    journal.append(item);
  });
  wrap.append(journal);
  return wrap;
}

async function handOver(episode, changed) {
  const answer = await confirmAction({ title: 'Passer le relais', accept: 'Passer le relais',
    lines: [['Alerte', episode.title], ['Effet', 'Plus personne n’en est responsable tant que quelqu’un ne la prend pas.']],
    reasonLabel: 'Consigne pour la suite', reasonRequired: true,
    extraField: { id: 'handover-recipient', label: 'Proposer à (facultatif)', placeholder: 'Nom de la personne ou de l’équipe',
      hint: 'La personne n’est pas prévenue : elle le verra sur l’alerte.' } });
  if (!answer.confirmed) return;
  if (!answer.reason) { toast('Le relais demande une consigne', 'error'); return; }
  await send(episode.id, 'handover', { recipient: answer.extra, note: answer.reason }, 'Relais passé', changed);
}

async function addNote(episode, changed) {
  const answer = await confirmAction({ title: 'Ajouter une note', accept: 'Ajouter',
    lines: [['Alerte', episode.title]], reasonLabel: 'Note', reasonRequired: true });
  if (!answer.confirmed || !answer.reason) return;
  await send(episode.id, 'notes', { note: answer.reason }, 'Note ajoutée', changed);
}

/** Les alertes que la liste active ne montre plus. `open` ouvre la fiche d'un épisode. */
export function historyList(episodes, open) {
  const list = el('ul', 'alert-history');
  episodes.forEach((episode) => {
    const item = el('li');
    const text = el('div', 'alert-text');
    text.append(el('strong', null, episode.title),
      el('span', 'muted', `${episode.processName} · ouverte ${stamp(episode.openedAt)}, vue pour la dernière fois ${stamp(episode.lastSeenAt)}`));
    if (episode.statusReason) text.append(el('span', 'hint', `${episode.statusReason} · ${stamp(episode.statusAt)}`));
    const line = followUpLine({ owner: episode.owner, lastNote: episode.notes.at(-1) });
    if (line) text.append(line);
    item.append(statusTag(episode), text, button('ghost', 'Voir le suivi', episode.title, () => open(episode.id)));
    list.append(item);
  });
  return list;
}
