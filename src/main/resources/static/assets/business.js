// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Contexte métier déclaré d'un processus (lot 6) : criticité, échéance, impact. Tout ici est
// déclaré par un humain, rien n'est mesuré — chaque libellé le dit. Sans dépendance au DOM, pour
// se tester sous Node.

export const CRITICALITY_LABELS = { CRITICAL: 'Critique', HIGH: 'Élevée', MEDIUM: 'Moyenne', LOW: 'Faible' };
const ORDER = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'];

/** Rang de tri : une criticité non déclarée vient après les déclarées, jamais entre elles. */
export function criticalityRank(business) {
  const index = ORDER.indexOf(business?.criticality);
  return index < 0 ? ORDER.length : index;
}

function span(minutes) {
  if (minutes < 60) return `${minutes} min`;
  const rest = minutes % 60;
  return rest ? `${Math.floor(minutes / 60)} h ${String(rest).padStart(2, '0')}` : `${minutes / 60} h`;
}

/**
 * L'échéance du jour lue contre l'horloge. « Passée depuis » décrit l'heure, pas le travail :
 * l'agent ne sait pas si le lot du jour a été livré avant l'échéance.
 */
export function deadlineStatus(business, now = Date.now()) {
  if (!business?.deadlineAt) return null;
  const at = Date.parse(business.deadlineAt);
  if (Number.isNaN(at)) return null;
  const minutes = Math.round((at - now) / 60000);
  return minutes >= 0
    ? { passed: false, text: `Échéance ${business.deadline} : il reste ${span(minutes)}` }
    : { passed: true, text: `Échéance ${business.deadline} passée depuis ${span(-minutes)}` };
}

/** Les fragments à afficher, dans l'ordre ; vide quand rien n'est déclaré. */
export function businessFacts(business, now = Date.now()) {
  if (!business) return [];
  const facts = [];
  if (business.criticality) {
    facts.push({ kind: 'criticality', tone: business.criticality.toLowerCase(),
      text: `Criticité ${CRITICALITY_LABELS[business.criticality] || business.criticality}` });
  }
  const deadline = deadlineStatus(business, now);
  if (deadline) facts.push({ kind: 'deadline', tone: deadline.passed ? 'passed' : 'pending', text: deadline.text });
  if (business.impact) facts.push({ kind: 'impact', tone: null, text: `Impact déclaré : ${business.impact}` });
  return facts;
}
