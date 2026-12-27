// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

/**
 * Fonctions pures de présentation et de règles UX pour la vue Supervision AMIS (§18).
 * Séparées du DOM afin d'être vérifiées directement en tests unitaires Node.js.
 */

export const HEALTH_BADGES = {
  UP: { label: 'Opérationnelle (UP)', tone: 'ok' },
  DEGRADED: { label: 'Dégradée', tone: 'warn' },
  DOWN: { label: 'Indisponible (DOWN)', tone: 'danger' },
  UNKNOWN: { label: 'Inconnue', tone: 'neutral' },
};

export const RECONCILIATION_BADGES = {
  CONFIRMED_PUSH_PULL: { label: 'Confirmée Push+Pull', tone: 'ok' },
  PUSH_ONLY: { label: 'Push seul', tone: 'accent' },
  PULL_ONLY: { label: 'Pull seul', tone: 'warn' },
  MISMATCH: { label: 'Écart Push/Pull', tone: 'danger' },
  NOT_APPLICABLE: { label: 'Direct', tone: 'neutral' },
};

export const SUPPRESSION_BADGES = {
  NONE: { label: 'Non supprimée', tone: 'ok' },
  SILENCED: { label: 'Silencée', tone: 'pending' },
  INHIBITED: { label: 'Inhibée', tone: 'pending' },
  UNKNOWN: { label: 'Suppression inconnue', tone: 'warn' },
};

export const SEVERITY_TONES = {
  CRITICAL: 'danger',
  HIGH: 'danger',
  WARNING: 'warn',
  INFO: 'accent',
  UNKNOWN: 'neutral',
};

export const DSL_STEPS = ['DRAFT', 'TESTED', 'SHADOW', 'ACTIVE'];

export const PROMQL_PRESETS = [
  {
    id: 'up',
    label: 'Cibles actives (up)',
    promql: 'up{job!=""}',
    hint: 'Vérifie quelles cibles Prometheus répondent au scrape.',
  },
  {
    id: 'http_5xx',
    label: 'Erreurs HTTP 5xx (5m)',
    promql: 'sum by (application) (rate(http_server_requests_seconds_count{status=~"5.."}[5m]))',
    hint: 'Taux d’erreurs serveur 5xx par application sur 5 minutes.',
  },
  {
    id: 'latency_p95',
    label: 'Latence HTTP p95 (5m)',
    promql: 'histogram_quantile(0.95, sum by (le) (rate(http_server_requests_seconds_bucket{uri!~"/actuator.*"}[5m])))',
    hint: '95e centile de latence hors routes techniques.',
  },
  {
    id: 'jvm_heap',
    label: 'Mémoire Heap JVM',
    promql: 'sum by (instance) (jvm_memory_used_bytes{area="heap"}) / sum by (instance) (jvm_memory_max_bytes{area="heap"} > 0)',
    hint: 'Ratio d’utilisation du tas JVM par instance.',
  },
];

export function badgeForHealth(state) {
  return HEALTH_BADGES[state] || HEALTH_BADGES.UNKNOWN;
}

export function badgeForReconciliation(state) {
  return RECONCILIATION_BADGES[state] || RECONCILIATION_BADGES.NOT_APPLICABLE;
}

export function badgeForSuppression(state) {
  return SUPPRESSION_BADGES[state] || SUPPRESSION_BADGES.UNKNOWN;
}

export function dslStepState(currentState, step) {
  const curIdx = DSL_STEPS.indexOf(currentState);
  const stepIdx = DSL_STEPS.indexOf(step);
  if (curIdx < 0) {
    return currentState === 'DEPRECATED' || currentState === 'RETIRED' ? 'done' : 'upcoming';
  }
  if (stepIdx < curIdx) return 'done';
  if (stepIdx === curIdx) return 'current';
  return 'upcoming';
}

/**
 * Évalue si l'acteur courant peut promouvoir un parseur SHADOW en ACTIVE selon le principe
 * des quatre yeux (§15 / §20.3) : rôle PARSER_ADMIN requis ET acteur différent de l'auteur.
 */
export function evaluateFourEyesPromotion(def, actorName, isParserAdmin) {
  if (!isParserAdmin) {
    return { allowed: false, reason: 'Rôle PARSER_ADMIN requis pour promouvoir un parseur.' };
  }
  if (!def || def.status !== 'SHADOW') {
    return { allowed: false, reason: 'Seul un parseur en état SHADOW peut être promu en ACTIVE.' };
  }
  if (actorName && def.createdBy && actorName.toLowerCase() === def.createdBy.toLowerCase()) {
    return {
      allowed: false,
      reason: `Principe des quatre yeux : un second PARSER_ADMIN (autre que ${def.createdBy}) doit approuver le passage en ACTIVE.`,
    };
  }
  return { allowed: true, reason: 'Éligible à la promotion ACTIVE.' };
}

export function formatOutboxLag(pendingCount, oldestAgeSeconds) {
  const pending = Number(pendingCount) || 0;
  const age = Number(oldestAgeSeconds) || 0;
  if (pending === 0) {
    return { text: 'Outbox à jour (0 en attente)', tone: 'ok' };
  }
  const ageLabel = age >= 60 ? `${Math.floor(age / 60)} min ${age % 60} s` : `${age} s`;
  if (age >= 60) {
    return { text: `Outbox : ${pending} en attente (retard ${ageLabel})`, tone: 'danger' };
  }
  return { text: `Outbox : ${pending} en attente (${ageLabel})`, tone: 'warn' };
}

/**
 * Met en forme une réponse /api/v1/monitoring/sources/{id}/query (instantanée ou plage) sans jamais
 * masquer `truncated = true` ni assimiler une valeur `NaN` / absente à zéro.
 */
export function summarizePromqlResult(result) {
  if (!result || !Array.isArray(result.series)) {
    return { lines: ['Aucun résultat retourné.'], truncated: false, emptyOrNanCount: 0, warnings: [] };
  }
  let emptyOrNanCount = 0;
  const lines = result.series.map((s) => {
    const labels = Object.entries(s.metric || {})
      .map(([k, v]) => `${k}="${v}"`)
      .join(', ');
    const selector = `{${labels}}`;
    if (Array.isArray(s.points)) {
      const valid = s.points.filter((p) => typeof p.value === 'number' && Number.isFinite(p.value));
      emptyOrNanCount += s.points.length - valid.length;
      const last = valid[valid.length - 1];
      return last
        ? `${selector} => ${valid.length}/${s.points.length} points (dernier : ${last.value})`
        : `${selector} => Aucune mesure exploitable (NaN/vide)`;
    }
    const num = typeof s.value === 'number' ? s.value : null;
    if (num === null || !Number.isFinite(num)) {
      emptyOrNanCount += 1;
      return `${selector} => Aucune mesure (NaN / vide)`;
    }
    return `${selector} => ${num}`;
  });
  return {
    lines: lines.length ? lines : ['Série vide (aucune donnée sur ce sélecteur).'],
    truncated: Boolean(result.truncated),
    emptyOrNanCount,
    warnings: Array.isArray(result.warnings) ? result.warnings : [],
  };
}

export function buildMonitoringHash(tab, filters = {}) {
  const search = new URLSearchParams();
  if (tab && tab !== 'sources') search.set('onglet', tab);
  for (const [k, v] of Object.entries(filters)) {
    if (v !== undefined && v !== null && String(v).trim() !== '') {
      search.set(k, String(v).trim());
    }
  }
  const q = search.toString();
  return q ? `#/monitoring?${q}` : '#/monitoring';
}
