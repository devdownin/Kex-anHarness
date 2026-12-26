// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Mémoire long-terme du modèle : ce qu'il retient au-delà d'une conversation, via l'outil
// remember_fact. Lecture (courante ou historique ?asOf=) et suppression seulement ici — écrire
// n'est jamais un geste d'opérateur, c'est au modèle de choisir quoi retenir.

import {
  $, ago, api, busy, confirmAction, el, empty, params, render, report, stamp, toast,
} from './core.js';

const BASE = '/api/agent/memory';

let currentAsOf = null;
let currentFilter = '';
let lastData = null;

function toLocalInputValue(iso) {
  if (!iso) return '';
  const date = new Date(iso);
  if (!Number.isFinite(date.getTime())) return '';
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function ensureControls(host) {
  const panel = host.parentElement;
  if (!panel || panel.querySelector('#memory-controls')) return;
  const bar = el('div', 'bitemporal-bar stack');
  bar.id = 'memory-controls';

  const row = el('div', 'bitemporal-row');
  const searchWrap = el('search', 'memory-search');
  const searchLabel = el('label', 'sr-only', 'Filtrer les souvenirs');
  searchLabel.htmlFor = 'memory-filter-input';
  const searchInput = el('input');
  searchInput.type = 'search';
  searchInput.id = 'memory-filter-input';
  searchInput.placeholder = 'Filtrer les souvenirs…';
  searchInput.value = currentFilter;
  searchInput.addEventListener('input', () => {
    currentFilter = searchInput.value;
    if (lastData) renderTable(host, lastData);
  });
  searchWrap.append(searchLabel, searchInput);

  const timeGroup = el('div', 'filters');
  timeGroup.setAttribute('role', 'group');
  timeGroup.setAttribute('aria-label', 'Vue temporelle de la mémoire');

  const nowBtn = el('button', 'chip-toggle', 'Maintenant');
  nowBtn.type = 'button';
  nowBtn.dataset.asofPreset = 'now';
  nowBtn.setAttribute('aria-pressed', 'true');

  const dayBtn = el('button', 'chip-toggle', '-24 h');
  dayBtn.type = 'button';
  dayBtn.dataset.asofPreset = '24h';
  dayBtn.setAttribute('aria-pressed', 'false');

  const weekBtn = el('button', 'chip-toggle', '-7 j');
  weekBtn.type = 'button';
  weekBtn.dataset.asofPreset = '7d';
  weekBtn.setAttribute('aria-pressed', 'false');

  const dateLabel = el('label', 'sr-only', 'Date historique');
  dateLabel.htmlFor = 'memory-asof-input';
  const dateInput = el('input');
  dateInput.type = 'datetime-local';
  dateInput.id = 'memory-asof-input';
  dateInput.className = 'bitemporal-input';

  const setPressed = (active) => {
    nowBtn.setAttribute('aria-pressed', String(active === 'now'));
    dayBtn.setAttribute('aria-pressed', String(active === '24h'));
    weekBtn.setAttribute('aria-pressed', String(active === '7d'));
  };

  nowBtn.addEventListener('click', () => {
    currentAsOf = null;
    dateInput.value = '';
    setPressed('now');
    list();
  });
  dayBtn.addEventListener('click', () => {
    currentAsOf = new Date(Date.now() - 86_400_000).toISOString();
    dateInput.value = toLocalInputValue(currentAsOf);
    setPressed('24h');
    list();
  });
  weekBtn.addEventListener('click', () => {
    currentAsOf = new Date(Date.now() - 7 * 86_400_000).toISOString();
    dateInput.value = toLocalInputValue(currentAsOf);
    setPressed('7d');
    list();
  });
  dateInput.addEventListener('change', () => {
    if (!dateInput.value) {
      currentAsOf = null;
      setPressed('now');
    }
    else {
      const parsed = new Date(dateInput.value);
      if (!Number.isFinite(parsed.getTime())) return;
      currentAsOf = parsed.toISOString();
      setPressed('custom');
    }
    list();
  });

  timeGroup.append(nowBtn, dayBtn, weekBtn, dateLabel, dateInput);
  row.append(searchWrap, timeGroup);

  const banner = el('p', 'banner bitemporal-banner');
  banner.id = 'memory-asof-banner';
  banner.setAttribute('role', 'status');
  banner.hidden = true;

  bar.append(row, banner);
  panel.insertBefore(bar, host);
}

function updateBanner() {
  const banner = $('#memory-asof-banner');
  if (!banner) return;
  if (currentAsOf) {
    banner.textContent = `Vue historique au ${stamp(currentAsOf)} (lecture seule — suppression masquée).`;
    banner.hidden = false;
  }
  else {
    banner.textContent = '';
    banner.hidden = true;
  }
}

export async function list() {
  const host = $('#memory-list');
  const urlFilter = params().get('memoryFilter');
  if (urlFilter !== null) {
    currentFilter = urlFilter;
  }
  ensureControls(host);
  const input = $('#memory-filter-input');
  if (input && urlFilter !== null) input.value = currentFilter;
  updateBanner();
  await render(host, load, (data) => {
    lastData = data;
    return buildContent(data);
  });
}

function renderTable(host, data) {
  host.replaceChildren(buildContent(data));
}

function buildContent(data) {
  if (data.disabled) {
    return empty('Mémoire long-terme désactivée.',
      'kex.agent.memory.enabled vaut false : le modèle ne retient rien au-delà d’une conversation.',
      { href: '#/settings', label: 'Voir la configuration' });
  }
  const rows = data.rows || [];
  if (!rows.length) {
    return empty(currentAsOf ? 'Aucun souvenir actif à cette date.' : 'Aucun souvenir retenu.',
      currentAsOf
        ? 'Aucun fait n’était encore actif à l’instant sélectionné.'
        : 'L’agent n’a encore rien jugé utile de garder d’une conversation à l’autre.',
      currentAsOf ? null : { href: '#/chat', label: 'Ouvrir une conversation' });
  }
  const needle = currentFilter.trim().toLowerCase();
  const shown = needle ? rows.filter((row) =>
    `${row.content || ''} ${row.conversationId || ''}`.toLowerCase().includes(needle)) : rows;
  if (!shown.length) {
    return empty('Aucun souvenir ne correspond au filtre.', `${rows.length} souvenir(s) actif(s) au total.`);
  }

  const readOnly = Boolean(currentAsOf);
  const table = el('table', 'grid');
  const caption = el('caption', 'sr-only',
    readOnly ? `Faits mémorisés actifs au ${stamp(currentAsOf)}` : 'Faits mémorisés actifs');
  table.append(caption);

  const head = el('thead');
  const headRow = el('tr');
  const headers = readOnly ? ['Souvenir', 'Conversation', 'Retenu'] : ['Souvenir', 'Conversation', 'Retenu', 'Actions'];
  headers.forEach((label) => {
    const th = el('th', label === 'Actions' ? 'sr-only' : null, label);
    th.scope = 'col';
    headRow.append(th);
  });
  head.append(headRow);
  table.append(head);

  const body = el('tbody');
  shown.forEach((row) => body.append(memoryRow(row, readOnly)));
  table.append(body);

  const scroll = el('div', 'scroll-x');
  scroll.tabIndex = 0;
  scroll.setAttribute('role', 'region');
  scroll.setAttribute('aria-label', 'Faits mémorisés');
  scroll.append(table);
  return scroll;
}

/**
 * La route n'existe que sous `kex.agent.memory.enabled` : un 404 ici dit « éteinte », pas
 * « cassée ». Les confondre afficherait « Ressource inconnue » et un bouton « Réessayer » qui ne
 * réussira jamais, là où le motif réel tient en une propriété à changer.
 */
async function load() {
  try {
    const url = currentAsOf ? `${BASE}?asOf=${encodeURIComponent(currentAsOf)}` : BASE;
    return { rows: await api(url) };
  }
  catch (error) {
    if (error.status === 404) return { disabled: true };
    throw error;
  }
}

function memoryRow(row, readOnly) {
  const line = el('tr');
  line.append(el('td', null, row.content));
  line.append(el('td', 'mono', row.conversationId || '—'));
  const when = el('td');
  when.append(ago(row.createdAt));
  line.append(when);

  if (!readOnly) {
    const actions = el('td');
    const remove = el('button', 'ghost danger', 'Oublier');
    remove.type = 'button';
    // Sans libellé, un lecteur d'écran n'entend qu'« Oublier » répété autant de fois qu'il y a de
    // lignes, sans jamais dire lequel des souvenirs part.
    remove.setAttribute('aria-label', `Oublier : ${excerpt(row.content)}`);
    remove.addEventListener('click', () => busy(remove, () => forget(row)));
    actions.append(remove);
    line.append(actions);
  }
  return line;
}

const excerpt = (content) => (content.length > 80 ? `${content.slice(0, 80)}…` : content);

async function forget(row) {
  const confirmed = await confirmAction({
    title: 'Confirmer la suppression du souvenir',
    accept: 'Supprimer',
    lines: [
      ['Souvenir', row.content],
      ['Conversation', row.conversationId || '—'],
    ],
  });
  if (!confirmed) return;
  try {
    await api(`${BASE}/${encodeURIComponent(row.id)}`, { method: 'DELETE' });
    toast('Souvenir supprimé.');
    await list();
  }
  catch (error) {
    report(error);
  }
}
