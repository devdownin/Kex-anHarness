// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// L'échelle de risque unique de la console, N0–N3 (RiskLevel côté serveur), sans DOM : testée sous
// Node (src/test/frontend/risk-scale.mjs). Elle remplace les niveaux « Lecture / Écriture /
// Administration / Effet à vérifier » : un seul référentiel pour les outils MCP et les approbations.

export const RISK_LEVELS = {
  N0: { name: 'Lecture seule', regime: 'Sans effet sur le système : exécutable sans validation.' },
  N1: { name: 'Faible, réversible', regime: 'Effet limité et réversible, déclaré comme tel par l’exploitant.' },
  N2: { name: 'Modéré', regime: 'Validation humaine et plan de retour arrière requis : jamais exécutée par l’agent seul.' },
  N3: { name: 'Critique', regime: 'Interdite à l’agent, même approuvée : l’action se mène hors agent.' },
};

const DESTRUCTIVE = /(^|[_-])(delete|remove|drop|purge|destroy|truncate|reset)([_-]|$)/;
const WRITING = /(^|[_-])(create|update|write|set|publish|send|restart|enable|disable|approve|reject)([_-]|$)/;

/**
 * Le niveau d'un outil MCP d'après ce que le serveur déclare. N1 ne se déduit jamais : la
 * réversibilité ne se lit pas dans une annotation. Un outil dont les effets ne sont pas déclarés n'a
 * pas de niveau : il est « non classé », signalé, et aucun niveau ne lui est prêté.
 */
export function toolRisk(tool = {}) {
  const annotations = tool.annotations || {};
  const name = String(tool.name || '').toLowerCase();
  if (annotations.destructiveHint === true || DESTRUCTIVE.test(name)) {
    return { level: 'N3', classified: true, basis: 'Peut modifier ou supprimer durablement des données.' };
  }
  if (tool.readOnlyByPolicy === true || annotations.readOnlyHint === true) {
    return { level: 'N0', classified: true, basis: 'Aucune écriture n’est déclarée par le serveur.' };
  }
  if (annotations.readOnlyHint === false || WRITING.test(name)) {
    return { level: 'N2', classified: true, basis: 'Peut modifier un système ou déclencher une action externe.' };
  }
  return { level: null, classified: false,
    basis: 'Le serveur ne précise pas les effets de cet outil : aucun niveau ne lui est prêté. '
      + 'Dans une investigation, le harnais traite un outil inconnu comme N3.' };
}

/** Libellé court d'un niveau ; {@code null} ou inconnu se dit tel, jamais rangé dans un autre. */
export function riskLabel(level, classified = true) {
  if (!classified) return 'Non classé';
  if (!RISK_LEVELS[level]) return level ? `${level} · niveau inconnu` : 'Niveau non déclaré';
  return `${level} · ${RISK_LEVELS[level].name}`;
}

/**
 * Vrai quand un appel direct doit être confirmé : un niveau à effet (N1 à N3). Un outil non classé
 * n'est pas confirmé — il est signalé (docs/MCP-UI-UX.md) ; lui prêter N3 pour le confirmer serait
 * affirmer un niveau qu'aucune source ne donne.
 */
export function needsConfirmation(level) {
  return ['N1', 'N2', 'N3'].includes(level);
}
