// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Mise à plat d'une lecture relayée (activité d'un topic, diagnostic de DLQ), sans DOM : testée sous
// Node (src/test/frontend/kafka-reading.mjs). La console ne connaît pas la forme exacte de chaque
// outil et ne la devine pas : elle montre les champs rendus, sous leur nom, sans en tirer de verdict.

const MAX_INLINE = 5;

const isMeasured = (value) => value && typeof value === 'object' && !Array.isArray(value)
  && typeof value.measured === 'boolean';

/**
 * Un outil multi-topics rend une liste : on n'en garde que la ligne du topic ouvert, et rien si
 * elle n'y est pas — afficher la ligne d'un autre topic serait pire que n'en afficher aucune.
 */
function subject(data, topic) {
  if (!data || typeof data !== 'object') return null;
  if (Array.isArray(data.topics) && data.topics.every((row) => row && typeof row === 'object')) {
    return data.topics.find((row) => (row.topic ?? row.name) === topic) ?? null;
  }
  return data;
}

function fact(label, value, depth) {
  // Un champ rendu nul n'est pas un zéro : il est dit absent, jamais omis.
  if (value === null || value === undefined) return [{ label, kind: 'absent' }];
  if (isMeasured(value)) {
    return [{ label, kind: 'measured', measured: value.measured, value: value.value ?? null, reason: value.reason ?? null }];
  }
  if (Array.isArray(value)) {
    const scalars = value.every((item) => item === null || typeof item !== 'object');
    return scalars && value.length <= MAX_INLINE
      ? [{ label, kind: 'value', value: value.length ? value.join(', ') : '(liste vide)' }]
      : [{ label, kind: 'count', value: value.length }];
  }
  if (typeof value === 'object') {
    if (depth > 0) return [{ label, kind: 'count', value: Object.keys(value).length }];
    return Object.entries(value).flatMap(([key, nested]) => fact(`${label} · ${key}`, nested, depth + 1));
  }
  return [{ label, kind: 'value', value: String(value) }];
}

/** Les faits d'une lecture, dans l'ordre où l'outil les a rendus. */
export function readingFacts(data, topic) {
  const row = subject(data, topic);
  if (!row) return [];
  if (typeof row !== 'object') return [{ label: 'valeur', kind: 'value', value: String(row) }];
  return Object.entries(row).flatMap(([key, value]) => fact(key, value, 0));
}

/** Vrai quand l'outil a rendu une liste de topics qui ne contient pas celui-ci. */
export function topicMissing(data, topic) {
  return Boolean(data && Array.isArray(data.topics) && subject(data, topic) === null);
}
