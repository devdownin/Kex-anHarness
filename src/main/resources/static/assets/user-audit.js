// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// L'audit d'architecture dans l'espace utilisateur, quand MyArchitec est raccordé : des demandes guidées
// et le suivi des étapes d'un audit. Module pur, sans DOM, pour être testé sans navigateur.
//
// Le raccordement se lit dans les compétences approuvées : MyArchitec les publie (kex://skills), un
// humain les approuve, et leur titre commence par leur nom. Un utilisateur CHAT ne voit pas les serveurs
// MCP ; il voit les compétences qu'il peut utiliser, et c'est exactement ce qu'il faut savoir.

const AUDIT_SKILL = 'software-architecture-audit';
const SPEC_SKILL = 'software-specification-discovery';

const startsWith = (skill, name) => typeof skill?.title === 'string' && skill.title.startsWith(name);

/** Les compétences MyArchitec approuvées, ou null pour chacune absente. */
export function auditSkills(skills) {
  const rows = Array.isArray(skills) ? skills : [];
  return { audit: rows.find((s) => startsWith(s, AUDIT_SKILL)) || null, specs: rows.find((s) => startsWith(s, SPEC_SKILL)) || null };
}

// Chaque demande reprend un prompt MCP de MyArchitec (audit-readonly, audit-compare, spec-discovery) :
// lecture seule d'abord, les analyses qui exécutent du code restent derrière une validation humaine.
const SAFETY = 'Reste en lecture seule : ne lance ni run_static_analysis ni run_architecture_rules, et signale ce qui n’a pas pu être vérifié au lieu de le supposer conforme.';

const STARTERS = [
  { key: 'audit-readonly', skill: 'audit', title: 'Auditer une application', description: 'Pré-audit, synthèse de conformité et livrables, en lecture seule.',
    subjectLabel: 'Dépôt à auditer (chemin ou URL Git)', subjectPlaceholder: 'Exemple : /target ou https://github.com/acme/orders',
    prompt: `Suis la compétence ${AUDIT_SKILL}. Lance le pré-audit (bootstrap_audit) sur le dépôt indiqué, valide les résultats (validate_audit_results), puis génère les livrables (generate_audit_report). ${SAFETY}` },
  { key: 'architecture-map', skill: 'audit', title: 'Cartographier l’architecture', description: 'Couches, dépendances, cycles et points chauds de dette.',
    subjectLabel: 'Dépôt à cartographier (chemin ou URL Git)', subjectPlaceholder: 'Exemple : /target',
    prompt: `Cartographie le dépôt indiqué : architecture_map, dependency_graph puis analyze_debt_hotspots. Distingue ce qui est détecté dans le code de ce qui est vérifié. ${SAFETY}` },
  { key: 'kafka-flow', skill: 'audit', title: 'Cartographier les flux Kafka', description: 'Qui produit et qui consomme chaque topic, et quels services ont une base.',
    subjectLabel: 'Dépôt à analyser (chemin ou URL Git)', subjectPlaceholder: 'Exemple : /target',
    prompt: `Trace les flux Kafka du dépôt indiqué avec kafka_flow_graph : pour chaque service, les topics produits et consommés et l’accès à une base de données. Cite les appels dont le topic n’a pas pu être lu ; un service sans indice n’est pas « sans base ». ${SAFETY}` },
  { key: 'audit-compare', skill: 'audit', title: 'Comparer deux audits', description: 'Ce qui est apparu, résolu ou a régressé depuis le dernier audit.',
    subjectLabel: 'Les deux audits (audit-results.json de référence, puis actuel)', subjectPlaceholder: 'Exemple : /audit-output/v1/audit-results.json et /audit-output/v2/audit-results.json',
    prompt: `Compare les deux audits indiqués avec compare_audits. Commence par les constats nouveaux et les exigences régressées ; si les audits ne sont pas comparables, dis pourquoi avant tout chiffre. ${SAFETY}` },
  { key: 'spec-discovery', skill: 'specs', title: 'Retrouver les spécifications', description: 'Fonctions, interfaces et règles métier reconstituées depuis le code.',
    subjectLabel: 'Dépôt à analyser (chemin ou URL Git)', subjectPlaceholder: 'Exemple : /target',
    prompt: `Suis la compétence ${SPEC_SKILL}. Reconstitue les spécifications fonctionnelles et techniques du dépôt indiqué, en citant pour chacune le fichier qui la fonde. ${SAFETY}` },
];

/** Les demandes guidées que permettent les compétences approuvées ; aucune sans MyArchitec. */
export function auditStarters(skills) {
  const found = auditSkills(skills);
  return STARTERS.filter((starter) => found[starter.skill]).map(({ key, skill, ...starter }) => ({ ...starter, starterKey: key }));
}

/** Toutes les demandes guidées d'audit, pour retrouver un favori sans dépendre du catalogue chargé. */
export function auditStarter(title) {
  const found = STARTERS.find((starter) => starter.title === title);
  if (!found) return null;
  const { key, skill, ...starter } = found;
  return { ...starter, starterKey: key };
}

// Les étapes d'un audit, reconnues aux outils de MyArchitec appelés pendant la demande.
const PHASES = [
  { label: 'Collecte du dépôt', tools: ['bootstrap_audit', 'repository_inventory', 'bootstrap_spec_workspace'] },
  { label: 'Analyse de l’architecture', tools: ['architecture_map', 'dependency_graph', 'analyze_debt_hotspots', 'scan_heuristics', 'analyze_ast', 'discover_topology', 'extract_spec_surfaces', 'kafka_flow_graph'] },
  { label: 'Contrôle qualité', tools: ['validate_audit_results', 'validate_and_render_specs'] },
  { label: 'Livrables', tools: ['generate_audit_report', 'generate_spec_report', 'build_project_dossier', 'export_spec_artifacts'] },
];
const KNOWN = new Set(PHASES.flatMap((phase) => phase.tools));

/**
 * Le suivi d'un audit : une ligne par étape, « faite », « en échec » ou « pas encore ». Null si la
 * demande n'a appelé aucun outil de MyArchitec : le suivi ne se montre pas sur une demande ordinaire.
 * Une étape sautée n'est pas « faite » : seul un appel reçu la coche.
 */
export function auditProgress(tools, runningTool = null) {
  const calls = (Array.isArray(tools) ? tools : []).filter((call) => KNOWN.has(call?.tool));
  if (!calls.length && !KNOWN.has(runningTool)) return null;
  return PHASES.map((phase) => {
    const mine = calls.filter((call) => phase.tools.includes(call.tool));
    const failed = mine.length > 0 && mine.every((call) => call.failed === true);
    const state = mine.some((call) => call.failed !== true) ? 'done' : failed ? 'failed'
      : phase.tools.includes(runningTool) ? 'running' : 'pending';
    return { label: phase.label, state, text: { done: 'faite', failed: 'en échec', running: 'en cours', pending: 'pas encore' }[state] };
  });
}
