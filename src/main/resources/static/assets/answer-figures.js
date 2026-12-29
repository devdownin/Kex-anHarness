// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Relier un chiffre de la réponse à la vue qui l'affiche. Le modèle ne dit pas d'où vient un nombre et on
// ne le devine pas : le lien dit seulement « cette valeur figure dans cette vue », ce qui se vérifie en
// comparant les deux. Un nombre qu'aucune vue n'affiche reste du texte, donc se remarque.

const NUMBER = /(?<![\p{L}\p{N}_.,:/\-])\d{1,3}(?:[ \u00a0\u202f]\d{3})+(?:[.,]\d+)?(?![\p{L}\p{N}_:/\-]|[.,]\d)|(?<![\p{L}\p{N}_.,:/\-])\d+(?:[.,]\d+)?(?![\p{L}\p{N}_:/\-]|[.,]\d)/gu;
const UNIT = /^[ \u00a0\u202f]?(%|ms|s|min|h|msg\/s|Ko|Mo|Go)(?![\p{L}\p{N}])/u;

const parse = (raw) => Number(raw.replace(/[ \u00a0\u202f]/g, '').replace(',', '.'));
const unitAfter = (text) => UNIT.exec(text)?.[1] ?? '';

/** Les nombres d'un texte : où, combien, et l'unité qui les suit. Dates, heures, versions et noms exclus. */
export function figuresIn(text) {
  return [...text.matchAll(NUMBER)].map((found) => ({
    start: found.index, end: found.index + found[0].length, value: parse(found[0]),
    unit: unitAfter(text.slice(found.index + found[0].length)),
  }));
}

/** Le nombre qu'une case affiche seul, avec ou sans unité ; une date ou une durée composée n'en est pas un. */
export function shownFigure(text) {
  const [first, ...others] = figuresIn(text.trim());
  if (!first || others.length || first.start !== 0) return null;
  return { value: first.value, unit: first.unit };
}

/** Un chiffre seul sans unité (« 2 topics ») se retrouve partout par hasard : le lier ne prouverait rien. */
const telling = (figure) => figure.unit !== '' || !Number.isInteger(figure.value) || Math.abs(figure.value) >= 10;

const SHOWN = '.a2ui-measure-value:not(.unmeasured), .a2ui-table td .mono';

function cellFor(box, figure) {
  return [...box.querySelectorAll(SHOWN)].find((cell) => {
    const shown = shownFigure(cell.textContent);
    return shown && shown.value === figure.value && shown.unit === figure.unit;
  });
}

function unlink(answer) {
  answer.querySelectorAll('.figure-link').forEach((link) => link.replaceWith(link.textContent));
  answer.normalize();
}

/**
 * À appeler quand la réponse est complète, et de nouveau quand une vue a été rafraîchie : une valeur
 * qui n'y est plus perd son lien.
 */
export function linkFigures(answer, box) {
  if (!answer) return;
  unlink(answer);
  if (!box) return;
  const walker = document.createTreeWalker(answer, NodeFilter.SHOW_TEXT, {
    acceptNode: (node) => (node.parentElement.closest('code, pre, a, button') ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT),
  });
  const nodes = [];
  while (walker.nextNode()) nodes.push(walker.currentNode);
  for (const node of nodes) {
    // De la fin vers le début : couper le texte ne déplace pas les positions qui restent.
    for (const figure of figuresIn(node.data).filter(telling).reverse()) {
      const cell = cellFor(box, figure);
      if (!cell) continue;
      const surface = cell.closest('.a2ui-surface');
      const view = surface.querySelector('.a2ui-title')?.textContent || 'la vue';
      const rest = node.splitText(figure.start);
      rest.splitText(figure.end - figure.start);
      const link = document.createElement('button');
      link.type = 'button';
      link.className = 'figure-link';
      link.textContent = rest.data;
      link.title = `Cette valeur figure dans « ${view} »`;
      link.addEventListener('click', () => show(cell));
      rest.replaceWith(link);
    }
  }
}

function show(cell) {
  const fold = cell.closest('.a2ui-fold');
  // Par son titre, comme la personne le ferait : la vue retient ainsi qu'elle a été ouverte.
  if (fold && !fold.open) fold.querySelector('summary').click();
  cell.scrollIntoView({ block: 'center', inline: 'center' });
  cell.classList.remove('figure-found');
  void cell.offsetWidth;
  cell.classList.add('figure-found');
  cell.tabIndex = -1;
  cell.focus({ preventScroll: true });
}
