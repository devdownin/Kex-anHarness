// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Une preuve nomme un topic ou un groupe : ce nom ouvre son flux, sans quitter l'incident lu.

import { el } from './core.js';
import { knownNames, openTopic, topicHref } from './kafka.js';
import { splitNames } from './kafka-names.js';

function link(part) {
  const node = el('a', 'kafka-link', part.text);
  node.href = topicHref(part.topic, part.group);
  node.title = part.group
    ? `Retard du groupe sur ${part.topic}${part.others ? `, un des ${part.others + 1} topics qu’il lit` : ''}`
    : 'Ouvrir le flux de ce topic';
  node.addEventListener('click', (event) => {
    // Un nouvel onglet reste au navigateur ; le clic simple ouvre le panneau par-dessus la page.
    if (event.ctrlKey || event.metaKey || event.shiftKey) return;
    event.preventDefault();
    openTopic(part.topic, true, part.group);
  });
  return node;
}

/**
 * Rend cliquables les noms Kafka des éléments donnés, qui ne contiennent que du texte. Sans relevé du
 * broker, le texte reste ce qu'il est : l'absence de lien n'affirme rien.
 */
export async function linkNames(nodes) {
  const names = await knownNames();
  for (const node of nodes) {
    if (node.childElementCount) continue;
    const parts = splitNames(node.textContent, names);
    if (parts.some((part) => part.topic)) {
      node.replaceChildren(...parts.map((part) => (part.topic ? link(part) : document.createTextNode(part.text))));
    }
  }
}
