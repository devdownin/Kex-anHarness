// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Logique pure du panneau Assistant Flink SQL : validation des entrées, traduction honnête du
// statut de validation MCP et mise en forme des métadonnées de routage. Testée sous Node nu.

export const DIALECTS = [
  { id: 'FLINK_SQL', label: 'Flink SQL' },
  { id: 'KSQLDB', label: 'ksqlDB' },
  { id: 'SQL', label: 'SQL standard' },
];

const VALID_DIALECTS = new Set(DIALECTS.map((item) => item.id));
const MAX_QUESTION_LENGTH = 4000;
const MAX_CATALOG_LENGTH = 12000;

export function dialectLabel(dialect) {
  return DIALECTS.find((item) => item.id === dialect)?.label || dialect || 'Flink SQL';
}

/**
 * Un statut `VALID` n'est affiché vert que si le validateur MCP a effectivement répondu `validated: true`.
 * Hors de ce cas, l'interface refuse d'affirmer que la requête est validée.
 */
export function validationBadge(status, validated) {
  if (validated === true && status === 'VALID') {
    return { state: 'OK', label: 'Validée (lecture seule)' };
  }
  if (status === 'INVALID') {
    return { state: 'ERROR', label: 'Invalide selon le validateur' };
  }
  if (status === 'UNAVAILABLE') {
    return { state: 'WARNING', label: 'Validation indisponible' };
  }
  return { state: 'UNKNOWN', label: 'Validation non confirmée' };
}

export function buildRequestPayload({ question, dialect, catalogContext, conversationId } = {}) {
  const cleanQuestion = typeof question === 'string' ? question.trim() : '';
  if (!cleanQuestion) {
    return { ok: false, error: 'Décrivez la requête SQL attendue avant de lancer la génération.' };
  }
  if (cleanQuestion.length > MAX_QUESTION_LENGTH) {
    return { ok: false, error: `La question dépasse ${MAX_QUESTION_LENGTH} caractères.` };
  }

  const rawDialect = typeof dialect === 'string' && dialect.trim()
    ? dialect.trim().toUpperCase()
    : 'FLINK_SQL';
  if (!VALID_DIALECTS.has(rawDialect)) {
    return { ok: false, error: 'Le dialecte doit être FLINK_SQL, KSQLDB ou SQL.' };
  }

  const cleanCatalog = typeof catalogContext === 'string' ? catalogContext.trim() : '';
  if (cleanCatalog.length > MAX_CATALOG_LENGTH) {
    return { ok: false, error: `Le contexte catalogue dépasse ${MAX_CATALOG_LENGTH} caractères.` };
  }

  const payload = { question: cleanQuestion, dialect: rawDialect };
  if (cleanCatalog) payload.catalogContext = cleanCatalog;
  const cleanConversation = typeof conversationId === 'string' ? conversationId.trim() : '';
  if (cleanConversation) payload.conversationId = cleanConversation;
  return { ok: true, payload };
}

export function formatRoutingSummary(routing) {
  if (!routing || typeof routing !== 'object') return null;
  const task = routing.resolvedTask || routing.requestedTask || '';
  const target = [routing.provider, routing.model].filter(Boolean).join('/');
  const label = [task, routing.endpoint, target].filter(Boolean).join(' · ');
  if (!label) return null;
  return {
    label,
    fallback: Boolean(routing.fallbackUsed),
  };
}

export function formatTopicsContext(topics) {
  if (!Array.isArray(topics) || !topics.length) return '';
  const names = topics
    .map((topic) => (topic && typeof topic.name === 'string' ? topic.name.trim() : ''))
    .filter(Boolean)
    .slice(0, 40);
  if (!names.length) return '';
  return `Topics observés : ${names.join(', ')}`;
}
