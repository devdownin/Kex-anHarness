// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Le graphe de la carte des flux, sans DOM (testé sous Node : src/test/frontend/flow-graph.mjs).
// Deux sources, jamais fondues en silence : la topologie déclarée (`/api/agent/topology`) et ce que
// le broker montre (topics relevés, groupes trouvés par `kex_consumer_lag`). Chaque nœud et chaque
// arête garde son origine — déclaré, observé, ou les deux — parce qu'une arête déclarée que le
// broker ne voit pas est une information, pas une erreur à lisser.

export const COLUMNS = [
  ['producer', 'Producteurs'],
  ['topic', 'Topics'],
  ['group', 'Groupes'],
  ['consumer', 'Services aval'],
  ['dependency', 'Dépendances'],
];

const DECLARED = 'declared';
const OBSERVED = 'observed';
const BOTH = 'declared+observed';

/** Union de deux origines : déclaré et observé donnent « les deux ». */
export function mergeOrigin(left, right) {
  if (!left) return right;
  if (!right || left === right) return left;
  return BOTH;
}

/**
 * @param topology   la vue d'ensemble déclarée, ou {@code null} quand la topologie est éteinte
 * @param observed   les topics relevés ({@code KafkaTopics.topics}), ou {@code null} si illisibles
 * @param lags       topic → réponse de {@code /topics/{topic}/lag} (lecture réussie uniquement)
 */
export function buildFlowGraph({ topology = null, observed = null, lags = {} } = {}) {
  const nodes = new Map();
  const edges = new Map();

  const node = (kind, name, origin, extra = {}) => {
    const id = `${kind}:${name}`;
    const current = nodes.get(id);
    if (current) {
      current.origin = mergeOrigin(current.origin, origin);
      Object.assign(current, Object.fromEntries(Object.entries(extra).filter(([, value]) => value !== undefined)));
      return current;
    }
    const created = { id, kind, name, origin, ...extra };
    nodes.set(id, created);
    return created;
  };
  const edge = (from, to, origin) => {
    const id = `${from.id}→${to.id}`;
    const current = edges.get(id);
    if (current) current.origin = mergeOrigin(current.origin, origin);
    else edges.set(id, { id, from: from.id, to: to.id, origin });
  };

  const observedByName = new Map((observed || []).map((topic) => [topic.name, topic]));
  const topicNode = (name, origin) => {
    const seen = observedByName.get(name);
    const created = node('topic', name, origin, seen ? { deadLetter: Boolean(seen.deadLetter), records: seen.records } : {});
    // Un topic déclaré que le relevé contient est aussi observé : le broker le connaît.
    if (seen && origin === DECLARED) created.origin = mergeOrigin(created.origin, OBSERVED);
    return created;
  };

  const groupOwners = new Map();
  for (const service of topology?.services || []) {
    const groups = service.consumer_groups || [];
    groups.forEach((group) => groupOwners.set(group, service.service));
    for (const topic of service.produces || []) {
      edge(node('producer', service.service, DECLARED), topicNode(topic, DECLARED), DECLARED);
    }
    for (const topic of service.consumes || []) {
      const consumer = node('consumer', service.service, DECLARED, { owner: service.owner || undefined });
      // Un seul groupe : la chaîne topic → groupe → service est sans ambiguïté. Plusieurs, la
      // déclaration ne dit pas lequel lit quel topic : on relie le topic au service, sans deviner.
      if (groups.length === 1) {
        const group = node('group', groups[0], DECLARED);
        edge(topicNode(topic, DECLARED), group, DECLARED);
        edge(group, consumer, DECLARED);
      } else {
        edge(topicNode(topic, DECLARED), consumer, DECLARED);
      }
    }
    const anchor = nodes.get(`consumer:${service.service}`) || nodes.get(`producer:${service.service}`);
    if (anchor) {
      for (const dependency of service.depends_on || []) {
        edge(anchor, node('dependency', dependency, DECLARED), DECLARED);
      }
    }
  }
  for (const topic of topology?.topics || []) topicNode(topic, DECLARED);

  for (const [topic, lag] of Object.entries(lags || {})) {
    if (!lag || lag.unavailable) continue;
    const source = topicNode(topic, OBSERVED);
    for (const group of lag.groups || []) {
      if (!group.groupId) continue;
      const target = node('group', group.groupId, OBSERVED, { verdict: group.verdict || 'NOT_MEASURED', recordLag: group.recordLag });
      edge(source, target, OBSERVED);
      const owner = groupOwners.get(group.groupId);
      if (owner) edge(target, node('consumer', owner, DECLARED), DECLARED);
    }
  }

  // Un topic relevé sans lecteur ni déclaration n'a rien à relier : il est compté, pas dessiné.
  const linked = new Set([...edges.values()].flatMap((item) => [item.from, item.to]));
  const declaredTopics = new Set(topology?.topics || []);
  const unlinkedTopics = (observed || []).map((topic) => topic.name)
    .filter((name) => !linked.has(`topic:${name}`) && !declaredTopics.has(name));
  for (const name of unlinkedTopics) nodes.delete(`topic:${name}`);

  return { nodes: [...nodes.values()], edges: [...edges.values()], unlinkedTopics };
}

/** Les voisins d'un nœud dans les deux sens, jusqu'au bout : le rayon d'impact d'un incident. */
export function reach(graph, id) {
  const downstream = new Map();
  const upstream = new Map();
  const link = (from, to) => {
    if (!downstream.has(from)) downstream.set(from, []);
    if (!upstream.has(to)) upstream.set(to, []);
    downstream.get(from).push(to);
    upstream.get(to).push(from);
  };
  graph.edges.forEach((item) => link(item.from, item.to));
  // Un service qui lit un topic et en produit un autre est dessiné deux fois (colonnes « Services
  // aval » et « Producteurs ») : c'est le même service, et l'impact traverse.
  const ids = new Set(graph.nodes.map((item) => item.id));
  graph.nodes.filter((item) => item.kind === 'consumer' && ids.has(`producer:${item.name}`))
    .forEach((item) => link(item.id, `producer:${item.name}`));
  const walk = (start, links) => {
    const seen = new Set();
    const queue = [start];
    while (queue.length) {
      const current = queue.shift();
      for (const next of links.get(current) || []) {
        if (!seen.has(next)) { seen.add(next); queue.push(next); }
      }
    }
    return seen;
  };
  const after = walk(id, downstream);
  const before = walk(id, upstream);
  return { downstream: after, upstream: before, all: new Set([id, ...after, ...before]) };
}

/**
 * Colonnes ordonnées pour limiter les croisements : un passage de barycentres de gauche à droite,
 * puis de droite à gauche pour les producteurs. Déterministe, sans bibliothèque.
 */
export function layout(graph) {
  const byKind = new Map(COLUMNS.map(([kind]) => [kind, []]));
  graph.nodes.forEach((item) => byKind.get(item.kind)?.push(item));
  const incoming = new Map();
  const outgoing = new Map();
  graph.edges.forEach((item) => {
    if (!incoming.has(item.to)) incoming.set(item.to, []);
    if (!outgoing.has(item.from)) outgoing.set(item.from, []);
    incoming.get(item.to).push(item.from);
    outgoing.get(item.from).push(item.to);
  });
  const position = new Map();
  const order = (list, neighbours) => {
    const score = (item) => {
      const linked = (neighbours.get(item.id) || []).filter((id) => position.has(id));
      return linked.length ? linked.reduce((sum, id) => sum + position.get(id), 0) / linked.length : Number.POSITIVE_INFINITY;
    };
    list.sort((left, right) => score(left) - score(right) || left.name.localeCompare(right.name));
    list.forEach((item, index) => position.set(item.id, index));
  };
  byKind.get('topic').sort((left, right) => left.name.localeCompare(right.name))
    .forEach((item, index) => position.set(item.id, index));
  ['group', 'consumer', 'dependency'].forEach((kind) => order(byKind.get(kind), incoming));
  order(byKind.get('producer'), outgoing);
  return COLUMNS.map(([kind, label]) => ({ kind, label, nodes: byKind.get(kind) })).filter((column) => column.nodes.length);
}
