// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
// Le dépôt n'a pas de package.json : l'URL data conserve le format module sous Node 18 aussi.
const source = await readFile(new URL('../../main/resources/static/assets/user-audit.js', import.meta.url), 'utf8');
const { auditSkills, auditStarters, auditStarter, auditProgress } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

// Le raccordement se lit dans les compétences approuvées, par le nom en tête de leur titre.
const audit = { id: 's1', title: 'software-architecture-audit — Audit d’architecture (MCP myarchitec)' };
const specs = { id: 's2', title: 'software-specification-discovery — Spécifications (MCP myarchitec)' };
const other = { id: 's3', title: 'Vérifier un processus de commandes' };
const lookalike = { id: 's4', title: 'Mon software-architecture-audit maison' };

assert.deepEqual(auditSkills([other, audit]), { audit, specs: null });
assert.deepEqual(auditStarters([]), [], 'sans Argos Architect, pas d’encart');
assert.deepEqual(auditStarters(null), []);
assert.deepEqual(auditStarters([lookalike]), [], 'le nom doit ouvrir le titre');
assert.deepEqual(auditStarters([audit]).map((s) => s.starterKey), ['audit-readonly', 'architecture-map', 'kafka-flow', 'portfolio', 'project-dossier', 'audit-status', 'audit-compare']);
assert.deepEqual(auditStarters([audit, specs]).map((s) => s.starterKey).at(-1), 'spec-discovery');
assert.deepEqual(auditStarters([specs]).map((s) => s.starterKey), ['spec-discovery']);
for (const starter of auditStarters([audit, specs])) {
  assert.ok(starter.subjectLabel && starter.prompt, starter.title);
  // Une demande guidée n'ouvre jamais la porte aux analyses qui exécutent du code.
  assert.match(starter.prompt, /ne lance ni run_static_analysis ni run_architecture_rules/);
  assert.equal(starter.id, undefined, 'une demande guidée n’est pas une compétence');
}
assert.equal(auditStarter('Comparer deux audits').starterKey, 'audit-compare', 'un favori se retrouve sans catalogue');
assert.equal(auditStarter('inconnu'), null);

// Le suivi ne se montre que sur une demande qui a appelé Argos Architect.
assert.equal(auditProgress([{ tool: 'kex_consumer_lag' }]), null);
assert.equal(auditProgress([]), null);
assert.equal(auditProgress(undefined), null);
assert.equal(auditProgress([{ tool: 'compare_audits' }]), null, 'une comparaison n’est pas un audit en cours');

const states = (phases) => phases.map((p) => p.state);
assert.deepEqual(states(auditProgress([{ tool: 'bootstrap_audit' }])), ['done', 'pending', 'pending', 'pending']);
assert.deepEqual(states(auditProgress([{ tool: 'bootstrap_audit' }], 'validate_audit_results')), ['done', 'pending', 'running', 'pending']);
assert.deepEqual(states(auditProgress([], 'bootstrap_audit')), ['running', 'pending', 'pending', 'pending']);
// Le pré-audit complet fait trois étapes en un appel ; une vue transverse est une analyse.
assert.deepEqual(states(auditProgress([{ tool: 'run_pre_audit' }])), ['done', 'pending', 'done', 'done']);
assert.deepEqual(states(auditProgress([{ tool: 'kafka_landscape' }])), ['pending', 'done', 'pending', 'pending']);
assert.deepEqual(states(auditProgress([], 'generate_dex')), ['pending', 'pending', 'pending', 'running']);
assert.equal(auditProgress([{ tool: 'get_audit_summary' }]), null, 'lire un audit n’est pas en mener un');
// Une étape sautée n'est pas cochée : seul un appel reçu la coche.
assert.deepEqual(states(auditProgress([{ tool: 'bootstrap_audit' }, { tool: 'generate_audit_report' }])), ['done', 'pending', 'pending', 'done']);
// Un échec suivi d'une reprise réussie compte comme fait ; un échec seul, comme un échec.
assert.deepEqual(states(auditProgress([{ tool: 'validate_audit_results', failed: true }])), ['pending', 'pending', 'failed', 'pending']);
assert.deepEqual(states(auditProgress([{ tool: 'validate_audit_results', failed: true }, { tool: 'validate_audit_results' }])), ['pending', 'pending', 'done', 'pending']);
assert.deepEqual(auditProgress([{ tool: 'architecture_map' }])[1], { label: 'Analyse de l’architecture', state: 'done', text: 'faite' });

console.log('user-audit : ok');
