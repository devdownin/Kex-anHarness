// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Deux faits de la fiche incident qui n'ont pas de source dans Kafka, et qui viennent donc d'ailleurs :
// - les déploiements, lus dans le topic que la CI/CD alimente côté Explorer (kex_deployment_events) ;
// - les propriétaires, déclarés avec les services de la topologie de l'agent.
// Aucun n'est déduit : sans source, la fiche le dit au lieu d'afficher une piste vide qu'on lirait
// « rien n'a été déployé » ou un nom qu'on lirait « responsable désigné ».
// Module sans import, pour être testé tel quel sous Node.

const FAILED = new Set(['FAILED', 'FAILURE', 'ERROR', 'ROLLED_BACK', 'ROLLBACK', 'ABORTED', 'CANCELLED']);
const RUNNING = new Set(['RUNNING', 'IN_PROGRESS', 'STARTED', 'PENDING']);

function deploymentState(status) {
  const value = String(status || '').toUpperCase();
  if (FAILED.has(value)) return 'ERROR';
  if (RUNNING.has(value)) return 'RUNNING';
  return value ? 'OK' : 'UNKNOWN';
}

/**
 * La piste « Déploiements » d'une lecture de {@code /api/agent/kafka/deployments}.
 *
 * @returns {{ lane: object|null, note: string }} {@code lane} vaut {@code null} quand il n'y a pas de
 *          source : une piste vide dessinée dirait « aucun déploiement », ce que personne n'a mesuré
 */
export function deploymentLane(reading) {
  if (!reading) return { lane: null, note: 'Déploiements : lecture non faite.' };
  if (reading.unavailable) return { lane: null, note: `Déploiements indisponibles : ${reading.unavailable}` };
  const data = reading.data || {};
  if (data.status === 'NOT_CONFIGURED') {
    return { lane: null, note: 'Déploiements : aucune source déclarée. Kafka n’en garde pas trace ; '
      + 'l’Explorer les lit dans le topic que la CI/CD alimente (explorer.mcp.deployments.topic).' };
  }
  if (data.status === 'SOURCE_MISSING') {
    return { lane: null, note: `Déploiements : le topic déclaré ${data.source || ''} n’existe pas sur le cluster.`.replace('  ', ' ') };
  }
  const events = (data.events || []).map((event) => ({
    at: event.at,
    state: deploymentState(event.status),
    label: `${event.service}${event.version ? ` ${event.version}` : ''}`,
    detail: [
      event.status && `statut ${event.status}`,
      event.environment,
      event.actor && `par ${event.actor}`,
      event.timeSource === 'RECORD' && 'heure de publication, pas de déploiement',
      event.description,
    ].filter(Boolean).join(' · '),
  }));
  const complete = reading.coverage?.stopReason === 'EXHAUSTED';
  const source = data.source ? ` (${data.source})` : '';
  const note = events.length
    ? `Déploiements lus dans le topic de la CI/CD${source} : une proximité dans le temps, pas une cause.`
    : complete
      ? `Aucun déploiement publié dans la fenêtre${source}.`
      : `Aucun déploiement lu, mais la lecture de${source || ' la source'} n’est pas allée au bout : l’absence n’est pas prouvée.`;
  return { lane: { label: 'Déploiements', events }, note };
}

/**
 * Les services que la topologie déclare autour d'un topic, avec leur équipe. C'est un propriétaire
 * déclaré, pas un responsable d'incident : personne n'a été affecté.
 *
 * @param topology la vue d'ensemble de {@code /api/agent/topology}, ou {@code { disabled: true }}
 * @returns {{ owners: Array<{ service, owner, roles }>, note: string }}
 */
export function declaredOwners(topology, topic) {
  if (!topic) return { owners: [], note: '' };
  if (!topology || topology.disabled) {
    return { owners: [], note: 'Topologie non déclarée : aucun propriétaire connu pour ce topic.' };
  }
  const owners = [];
  for (const service of topology.services || []) {
    const roles = [];
    if ((service.produces || []).includes(topic)) roles.push('produit');
    if ((service.consumes || []).includes(topic)) roles.push('consomme');
    if (roles.length) owners.push({ service: service.service, owner: service.owner || null, roles });
  }
  if (!owners.length) {
    return { owners, note: `Aucun service déclaré ne produit ni ne consomme ${topic}.` };
  }
  const unnamed = owners.filter((entry) => !entry.owner).length;
  return {
    owners,
    note: unnamed
      ? `Équipe déclarée par la topologie ; ${unnamed} service(s) sans équipe déclarée.`
      : 'Équipe déclarée par la topologie : un propriétaire, pas un responsable affecté à l’incident.',
  };
}
