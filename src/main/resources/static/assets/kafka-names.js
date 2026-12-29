// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Retrouver, dans une phrase écrite par l'agent, les topics et les groupes que le broker connaît.
// Seul un nom relevé, présent en entier, est reconnu : un nom approchant n'est jamais rapproché.

const NAME_CHAR = /[A-Za-z0-9._-]/;
// Sous trois caractères, un nom se confond avec le texte ordinaire.
const MIN_LENGTH = 3;
const RANK = { STALLED: 0, BEHIND: 1, NOT_MEASURED: 2, CAUGHT_UP: 3 };

/** Une ligne par couple groupe–topic, le plus préoccupant d'abord ; {@code lags} : topic → relevé ou null. */
export function groupRows(lags) {
  const rows = [];
  for (const [topic, lag] of Object.entries(lags)) {
    for (const group of lag?.groups || []) {
      if (group.groupId) rows.push({ group: group.groupId, topic, verdict: group.verdict });
    }
  }
  return rows.sort((left, right) => (RANK[left.verdict] ?? 2) - (RANK[right.verdict] ?? 2)
    || left.group.localeCompare(right.group) || left.topic.localeCompare(right.topic));
}

function wholeName(text, start, end) {
  if (start > 0 && NAME_CHAR.test(text[start - 1])) return false;
  // Le point d'une fin de phrase n'appartient pas au nom ; celui de « orders.dlt » si.
  if (text[end] === '.') return end + 1 >= text.length || !NAME_CHAR.test(text[end + 1]);
  return end >= text.length || !NAME_CHAR.test(text[end]);
}

/**
 * Découpe {@code text} en morceaux ; ceux qui nomment un topic ou un groupe portent {@code topic}, et
 * {@code group} pour un groupe. Un groupe lit parfois plusieurs topics : celui que le texte cite
 * l'emporte, sinon le plus en retard, et {@code others} dit combien d'autres il lit.
 */
export function splitNames(text, { topics = [], groups = [] } = {}) {
  const topicNames = new Set(topics.map((topic) => topic.name));
  const groupNames = new Set(groups.map((row) => row.group));
  const names = [...new Set([...topicNames, ...groupNames])].filter((name) => name.length >= MIN_LENGTH)
    .sort((left, right) => right.length - left.length);
  const hits = [];
  for (const name of names) {
    for (let at = text.indexOf(name); at >= 0; at = text.indexOf(name, at + 1)) {
      const end = at + name.length;
      if (wholeName(text, at, end) && !hits.some((hit) => at < hit.end && end > hit.at)) hits.push({ at, end, name });
    }
  }
  hits.sort((left, right) => left.at - right.at);
  const cited = new Set(hits.map((hit) => hit.name).filter((name) => topicNames.has(name)));
  const parts = [];
  let from = 0;
  for (const { at, end, name } of hits) {
    if (at > from) parts.push({ text: text.slice(from, at) });
    const asGroup = groupNames.has(name)
      && (!topicNames.has(name) || /(groupe?s?|consommateurs?|consumers?)[\s:«"'`]*$/i.test(text.slice(0, at)));
    if (asGroup) {
      const rows = groups.filter((row) => row.group === name);
      const row = rows.find((candidate) => cited.has(candidate.topic)) || rows[0];
      parts.push({ text: name, group: name, topic: row.topic, others: rows.length - 1 });
    } else {
      parts.push({ text: name, topic: name });
    }
    from = end;
  }
  if (from < text.length) parts.push({ text: text.slice(from) });
  return parts;
}
