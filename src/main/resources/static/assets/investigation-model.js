// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Ce que les vues graphiques d'une investigation dessinent, calculé sans DOM (testé sous Node :
// src/test/frontend/investigation-model.mjs). Rien n'y est jugé : le parcours vient des transitions
// que le moteur a enregistrées, la matrice du registre des preuves que le harnais a tenu.

const MAIN = ['INGESTED', 'TRIAGED', 'HYPOTHESIZING', 'INVESTIGATING', 'EVALUATING', 'DIAGNOSED'];
// Les trois suites que la machine à états autorise après DIAGNOSED (InvestigationState).
const BRANCHES = {
  CONFIRMING: ['CONFIRMING', 'CLOSED'],
  AWAITING_APPROVAL: ['AWAITING_APPROVAL', 'REMEDIATING', 'VERIFYING', 'CLOSED'],
  REMEDIATING: ['REMEDIATING', 'VERIFYING', 'CLOSED'],
};
const EXITS = new Set(['ESCALATED', 'CANCELLED', 'VERIFICATION_FAILED']);

/**
 * Les étapes du parcours, chacune {@code done}, {@code current}, {@code upcoming} ou {@code skipped},
 * avec l'heure et la raison de son entrée quand elle a eu lieu. Tant que le diagnostic n'est pas posé,
 * la suite est inconnue : une étape {@code BRANCH} le dit au lieu de choisir une branche à l'avance.
 */
export function statePath(events = [], current) {
  const entries = new Map();
  const visits = new Map();
  for (const event of events) {
    if (!event?.to) continue;
    visits.set(event.to, (visits.get(event.to) || 0) + 1);
    entries.set(event.to, event);
  }
  const visited = (state) => visits.has(state) || state === current;
  const branchKey = Object.keys(BRANCHES).find((key) => visited(key));
  const sequence = [...MAIN, ...(branchKey ? BRANCHES[branchKey] : ['BRANCH', 'CLOSED'])];
  const exit = EXITS.has(current) ? current : null;
  const reached = new Set([...visits.keys(), current].filter(Boolean));
  // L'étape la plus avancée du parcours effectivement atteinte : tout ce qui la précède est fait.
  let last = -1;
  sequence.forEach((state, index) => { if (reached.has(state)) last = index; });
  const steps = sequence.map((state, index) => {
    const event = entries.get(state);
    let status;
    if (state === current) status = 'current';
    else if (index < last || reached.has(state)) status = 'done';
    else status = exit ? 'skipped' : 'upcoming';
    return { state, status, at: event?.at ?? null, reason: event?.reason ?? null, visits: visits.get(state) || 0 };
  });
  if (exit) {
    const event = entries.get(exit);
    // La sortie s'insère juste après la dernière étape franchie : c'est là que le parcours a bifurqué.
    steps.splice(last + 1, 0, { state: exit, status: 'exit', at: event?.at ?? null, reason: event?.reason ?? null, visits: 1 });
  }
  return steps;
}

/**
 * Hypothèses en lignes, preuves en colonnes. Chaque cellule dit le rôle de la preuve (pour, contre),
 * et si le harnais l'a comptée ou écartée — avec le motif. Sans registre, les citations de
 * l'hypothèse sont reprises telles quelles, et marquées non arbitrées.
 */
export function evidenceMatrix(hypotheses = [], ledger = null) {
  const entries = new Map((ledger?.hypotheses || []).map((entry) => [entry.hypothesis_id, entry]));
  const columns = [];
  const seen = new Set();
  const column = (id) => { if (!seen.has(id)) { seen.add(id); columns.push(id); } };
  const rows = hypotheses.map((hypothesis) => {
    const cells = new Map();
    const entry = entries.get(hypothesis.hypothesis_id);
    if (entry) {
      for (const verdict of entry.evidence || []) {
        const id = verdict.evidence_id ?? '?';
        column(id);
        cells.set(id, { role: verdict.role === 'refuting' ? 'against' : 'for', counted: verdict.counted === true,
          reason: verdict.counted ? null : verdict.ignored_reason || 'motif non rendu', tool: verdict.tool, arbitrated: true });
      }
    } else {
      const cite = (list, role) => (list || []).forEach((item) => {
        const id = item.evidence_id ?? '?';
        column(id);
        cells.set(id, { role, counted: null, reason: null, tool: item.tool, arbitrated: false });
      });
      cite(hypothesis.supporting_evidence, 'for');
      cite(hypothesis.refuting_evidence, 'against');
    }
    return { id: hypothesis.hypothesis_id, statement: hypothesis.statement, status: hypothesis.status,
      score: typeof hypothesis.confidence_score === 'number' ? hypothesis.confidence_score : null,
      blockers: entry?.blockers || [], cells };
  });
  columns.sort((left, right) => left.localeCompare(right, 'fr', { numeric: true }));
  return { columns, rows, threshold: typeof ledger?.confidence_threshold === 'number' ? ledger.confidence_threshold : null };
}
