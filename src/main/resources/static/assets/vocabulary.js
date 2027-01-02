// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Vocabulaire affiché : les valeurs d'énumération que rendent l'agent et les outils MCP, dites en
// français. Fonctions pures, sans DOM, testées sous Node (src/test/frontend/vocabulary.mjs). Une
// valeur inconnue reste affichée telle quelle : la masquer ferait croire qu'il n'y a rien à lire.

/** Motif d'arrêt d'un relevé ({@code Coverage.stopReason}). */
export const STOP_REASONS = {
  EXHAUSTED: 'relevé allé au bout',
  TIME_BUDGET: 'budget de temps épuisé',
  TOPIC_LIMIT: 'plafond de topics atteint',
  RECORD_LIMIT: 'plafond d’enregistrements atteint',
  CANCELLED: 'relevé annulé',
  PARTIAL_FAILURE: 'une source a échoué',
  NOT_REPORTED: 'aucune enveloppe de couverture rendue',
};

export function stopReasonLabel(reason) {
  if (!reason) return STOP_REASONS.NOT_REPORTED;
  return STOP_REASONS[reason] || reason;
}

/**
 * La phrase d'une couverture incomplète, ou {@code null} quand il n'y a rien à signaler. Une
 * enveloppe qui se dit incomplète tout en déclarant {@code EXHAUSTED} se contredit : l'écrire
 * « relevé partiel (EXHAUSTED) » faisait lire « allé au bout » comme motif d'une lecture partielle.
 * On nomme la contradiction et le détail que la source a rendu, sans trancher à sa place.
 */
export function coverageSentence(coverage) {
  if (!coverage || coverage.complete) return null;
  const missed = coverage.notReached?.length ? ` Non lu : ${coverage.notReached.join(', ')}.` : '';
  const detail = coverage.detail ? ` Détail de la source : ${coverage.detail}.` : '';
  if (coverage.stopReason === 'NOT_REPORTED' || !coverage.stopReason) {
    return { tone: 'unknown', text: `L’outil ne rend pas d’enveloppe de couverture : on ne sait pas si le relevé est allé au bout.${detail}` };
  }
  if (coverage.stopReason === 'EXHAUSTED') {
    return { tone: 'warning', text: 'Couverture contradictoire : la source déclare le relevé incomplet tout en disant '
      + `être allée au bout. Il est traité comme partiel : ce qui manque n’est pas « rien ».${detail}${missed}` };
  }
  return { tone: 'warning', text: `Relevé partiel : ${stopReasonLabel(coverage.stopReason)}. Ce qui manque n’est pas `
    + `« rien » : il n’a simplement pas été regardé.${detail}${missed}` };
}

/** Statut d'un appel d'outil enregistré par le harnais ({@code ToolObservation.status}). */
export const CALL_STATUSES = {
  SUCCESS: 'Réussi',
  ERROR: 'En échec',
  FAILED: 'En échec',
  TIMEOUT: 'Délai dépassé',
  DENIED: 'Refusé',
  REFUSED: 'Refusé',
  UNAVAILABLE: 'Source indisponible',
  SKIPPED: 'Non exécuté',
};

export function callStatusLabel(status) {
  if (!status) return 'statut non rendu';
  return CALL_STATUSES[status] || status;
}

/**
 * Un score sous son seuil ne s'affiche jamais égal ou supérieur à lui. 0,8499 arrondi à deux
 * décimales donnait « 0.85 · seuil 0.85 » sur une hypothèse que le harnais retenait sous le seuil :
 * on garde alors autant de décimales qu'il faut (trois au plus), puis on tronque.
 */
export function formatScore(score, threshold) {
  if (typeof score !== 'number' || !Number.isFinite(score)) return null;
  const two = score.toFixed(2);
  if (typeof threshold !== 'number' || score >= threshold || Number(two) < threshold) return two;
  const three = score.toFixed(3);
  if (Number(three) < threshold) return three;
  return (Math.floor(score * 1000) / 1000).toFixed(3);
}

/** Verdict de santé du cluster ({@code kex_cluster_health}), tel que l'outil le rend. */
export const CLUSTER_VERDICTS = {
  HEALTHY: ['OK', 'Cluster sain'],
  DEGRADED: ['WARNING', 'Cluster dégradé'],
  UNAVAILABLE: ['ERROR', 'Cluster injoignable'],
  UNKNOWN: ['UNKNOWN', 'État du cluster non mesuré'],
};

export function clusterVerdict(verdict) {
  return CLUSTER_VERDICTS[verdict] || ['UNKNOWN', verdict ? `Verdict « ${verdict} »` : 'Verdict non rendu'];
}

/** Verdict de rattrapage ({@code kex_catch_up_estimate}). */
export const CATCH_UP_VERDICTS = {
  CAUGHT_UP: ['OK', 'À jour'],
  CATCHING_UP: ['RUNNING', 'Rattrape'],
  NOT_CATCHING_UP: ['ERROR', 'Ne rattrape pas'],
  NOT_ESTIMABLE: ['UNKNOWN', 'Pas d’estimation'],
};

export function catchUpVerdict(verdict) {
  return CATCH_UP_VERDICTS[verdict] || ['UNKNOWN', verdict ? `Verdict « ${verdict} »` : 'Verdict non rendu'];
}

/** Valeur d'un {@code Measured} : {@code null} quand elle n'a pas été mesurée, jamais zéro. */
export function measured(candidate) {
  if (!candidate || typeof candidate !== 'object') return { value: null, reason: 'aucune mesure rendue' };
  if (candidate.measured !== true || candidate.value === null || candidate.value === undefined) {
    return { value: null, reason: candidate.reason || 'mesure absente, sans motif' };
  }
  return { value: candidate.value, reason: null };
}

/** Nature d'un changement relevé par {@code kex_recent_changes}. */
export const CHANGE_KINDS = {
  TOPIC_CREATED: 'topic créé',
  TOPIC_DELETED: 'topic supprimé',
  PARTITIONS_CHANGED: 'partitions modifiées',
  CONFIG_CHANGED: 'configuration modifiée',
  GROUP_APPEARED: 'groupe apparu',
  GROUP_DISAPPEARED: 'groupe disparu',
  OFFSETS_MOVED_BACK: 'offsets reculés (réinitialisation)',
  MEMBERS_JOINED: 'membres arrivés',
  MEMBERS_LEFT: 'membres partis',
};

export function changeKindLabel(kind) {
  return CHANGE_KINDS[kind] || kind || 'changement';
}

/** Ce que l'agent peut faire, partagé par les décisions et la conversation. */
export const CAPABILITIES = {
  NOTIFY: 'Notifier',
  CREATE_INCIDENT: 'Créer un incident',
  // « consumer » est le mot de Kafka ; le superviseur lit ce que l'action rétablit.
  RESTART_CONSUMER: 'Relancer la consommation',
  SCALE_CONSUMERS: 'Ajuster les consommateurs',
  PAUSE_CONSUMER: 'Suspendre la consommation',
  RESUME_CONSUMER: 'Reprendre la consommation',
  RESTART_CONNECTOR: 'Redémarrer un connecteur Connect',
  ROLLBACK_DEPLOYMENT: 'Revenir à la version précédente',
  REBALANCE_CLUSTER: 'Rééquilibrer le cluster',
  REPLAY_MESSAGES: 'Rejouer des messages',
  MODIFY_CONFIGURATION: 'Modifier une configuration',
  DECLARE_ANOMALY: 'Déclarer une anomalie',
  CLEAR_ANOMALY: 'Lever une anomalie',
};
