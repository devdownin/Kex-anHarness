// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Emporter une réponse avec ses preuves : les vues affichées dessous, mises en Markdown. Tout est lu
// dans la vue déjà dessinée, comme le font ses replis et les chiffres reliés : ce qui part est ce que la
// personne a sous les yeux, raisons d'absence et réserves comprises. Une courbe part par ses valeurs.

// Ces textes viennent de Kafka : un « | » casserait le tableau, un « < » ou un « [ » s'interpréterait
// chez qui relira le fichier.
const plain = (text) => String(text ?? '').replace(/\s+/g, ' ').trim().replace(/[\\|<[\]*`]/g, '\\$&');

const SKIPPED = '.a2ui-glance, .a2ui-action, .a2ui-plot, .a2ui-axis, .a2ui-legend, .a2ui-action-error, svg, button';

/** Le signe d'un verdict double sa couleur à l'écran ; dans un fichier, le mot suffit. */
const verdict = (tag) => plain([...tag.children].filter((node) => !node.matches('.state-mark'))
  .map((node) => node.textContent).join(' '));

/** Une valeur absente emporte sa raison : l'infobulle qui la portait ne se copie pas. */
function cell(td) {
  const absent = td.querySelector('.unmeasured') ?? (td.matches('.unmeasured') ? td : null);
  if (absent?.title) return `${plain(absent.textContent)} (${plain(absent.title)})`;
  const tag = td.querySelector('.state-tag');
  if (tag) return verdict(tag);
  const link = td.querySelector('a[href]');
  return link ? linked(link) : plain(td.textContent);
}

const linked = (link) => `[${plain(link.textContent)}](${link.href.replace(/[()\s]/g, encodeURIComponent)})`;

function table(node) {
  const headers = [...node.querySelectorAll('thead th')].map((th) => plain(th.textContent));
  const rows = [...node.querySelectorAll('tbody tr')].map((row) => [...row.cells].map(cell));
  const line = (cells) => `| ${cells.join(' | ')} |`;
  const caption = node.querySelector('caption');
  return [...(caption ? [`**${plain(caption.textContent)}**`, ''] : []),
    line(headers), line(headers.map(() => '---')), ...rows.map(line)].join('\n');
}

function measure(node) {
  const part = (name) => plain(node.querySelector(`.a2ui-measure-${name}`)?.textContent);
  return `- ${part('label')} : ${part('value')}${part('reason') ? ` (${part('reason')})` : ''}`;
}

function blocks(node) {
  if (node.matches(SKIPPED)) return [];
  if (node.matches('table')) return [table(node)];
  if (node.matches('.a2ui-measure')) return [measure(node)];
  if (node.matches('.a2ui-hop')) return [`- ${[...node.children].map((child) => plain(child.textContent)).filter(Boolean).join(' · ')}`];
  if (node.matches('.a2ui-title')) return [`### ${plain(node.textContent)}`];
  if (node.matches('a[href]')) return [linked(node)];
  if (node.matches('.a2ui-values > summary')) return [];
  if (node.matches('.banner')) return [`> ${plain(node.textContent)}`];
  if (node.matches('.state-tag')) return [`**${verdict(node)}**`];
  // Le texte posé à même un élément (paragraphe, badge) ; sinon, ses enfants.
  if (!node.childElementCount || node.matches('p, figcaption')) {
    const text = plain(node.textContent);
    return text ? [text] : [];
  }
  return [...node.children].flatMap(blocks);
}

/** Les vues d'une réponse en Markdown, ou une chaîne vide quand elle n'en a pas. */
export function surfacesInMarkdown(box) {
  const views = [...(box?.querySelectorAll('.a2ui-surface') ?? [])];
  // Deux puces se suivent sans ligne vide : c'est une seule liste.
  return views.map((view) => blocks(view).reduce((out, block, index, all) =>
    out + (index ? (block.startsWith('- ') && all[index - 1].startsWith('- ') ? '\n' : '\n\n') : '') + block, ''))
    .join('\n\n');
}

export function answerWithViews(text, box) {
  const views = surfacesInMarkdown(box);
  return views ? `${text.trim()}\n\n---\n\n${views}\n` : text;
}

/**
 * Le fichier se lit seul, loin de la conversation : la question d'abord, les outils à la fin. Il est daté,
 * l'heure d'un relevé ne disant pas de quel jour elle est.
 */
export function exportedAnswer(question, text, box, tools = [], now = new Date()) {
  const names = [...new Set(tools)];
  return `# ${plain(question)}\n\n${answerWithViews(text, box).trim()}\n${
    names.length ? `\nOutils consultés : ${names.map((name) => `\`${name}\``).join(', ')}\n` : ''}\nExporté le ${now.toLocaleString('fr-FR', { dateStyle: 'long', timeStyle: 'short' })}\n`;
}
