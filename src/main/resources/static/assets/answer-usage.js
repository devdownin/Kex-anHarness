// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Jetons d'un échange en mots : ce qui est facturé, la place prise dans la fenêtre du modèle et la
// part reprise du cache. Une mesure que le fournisseur ne donne pas est dite, jamais affichée à zéro.

const NEARLY_FULL = 0.8;
const number = (value) => value.toLocaleString('fr-FR');

/** @returns {{ text: string, title: string, alert?: boolean }[]} */
export function usageLabels(usage, contextWindow = null) {
  if (!usage) return [];
  const labels = [];
  const parts = [];
  if (usage.inputTokens != null) parts.push(`${number(usage.inputTokens)} entrée`);
  if (usage.outputTokens != null) parts.push(`${number(usage.outputTokens)} sortie`);
  if (parts.length) {
    labels.push({ text: `${parts.join(' · ')} jetons`, title: 'Jetons déclarés par le fournisseur pour cet échange' });
  }
  if (usage.contextTokens == null) return labels;
  const share = contextWindow > 0 ? usage.contextTokens / contextWindow : null;
  labels.push(share == null
    ? { text: `contexte : ${number(usage.contextTokens)} jetons`,
      title: 'Ce que le modèle a relu à son dernier appel. La taille de sa fenêtre n’est pas configurée.' }
    : { text: `contexte : ${number(usage.contextTokens)} sur ${number(contextWindow)} jetons (${Math.round(share * 100)} %)`,
      title: 'Ce que le modèle a relu à son dernier appel, sur la fenêtre déclarée pour cet endpoint',
      alert: share >= NEARLY_FULL });
  labels.push(usage.cachedTokens == null || !usage.promptTokens
    ? { text: 'cache : non communiqué', title: 'Le fournisseur ne dit pas ce qu’il a repris de son cache' }
    : { text: `cache : ${Math.round((usage.cachedTokens / usage.promptTokens) * 100)} % relus`,
      title: `${number(usage.cachedTokens)} jetons repris du cache sur ${number(usage.promptTokens)} envoyés pendant l’échange` });
  return labels;
}
