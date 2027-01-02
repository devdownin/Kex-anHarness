// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Base de connaissance : les passages qu'une recherche par similarité renvoie avant chaque échange,
// pas une liste exhaustive — VectorStore (Spring AI) n'expose qu'ajouter, retirer et chercher,
// jamais énumérer. La recherche ici est donc le seul moyen de voir ce qui existe, avec les mêmes
// seuils que ceux appliqués avant un échange réel (KnowledgeController.search).

import { $, api, busy, confirmAction, el, empty, report, stamp, toast } from './core.js';

const BASE = '/api/agent/knowledge';

const DOC_TYPE_FACETS = [
  { id: '', label: 'Tous' },
  { id: 'ONTOLOGY', label: 'Ontologie' },
  { id: 'ARCH_DIFF', label: 'Diff architecture' },
  { id: 'SYSTEM_LANDSCAPE', label: 'Paysage système' },
  { id: 'APPLICATION_DOSSIER', label: 'Dossier application' },
];

const DOC_TYPE_LABELS = {
  ONTOLOGY: 'ONTOLOGY · Ontologie',
  ARCH_DIFF: 'ARCH_DIFF · Diff architecture',
  SYSTEM_LANDSCAPE: 'SYSTEM_LANDSCAPE · Paysage',
  APPLICATION_DOSSIER: 'APPLICATION_DOSSIER · Dossier app',
};

/**
 * Construit le panneau une seule fois : contrairement à une liste qui se rafraîchit sans risque,
 * réécrire ce panneau à chaque sondage de fond (la vue technique s'auto-rafraîchit) effacerait une
 * recherche en cours de lecture ou un formulaire d'ajout entamé, pour un gain nul — rien ici ne
 * change tout seul côté serveur entre deux sondages.
 */
export function panel() {
  const host = $('#knowledge-panel');
  if (host.firstChild) return;
  host.replaceChildren(build());
}

function toLocalInputValue(iso) {
  if (!iso) return '';
  const date = new Date(iso);
  if (!Number.isFinite(date.getTime())) return '';
  const pad = (n) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function build() {
  const wrap = el('div', 'stack');
  let selectedAsOf = null;
  let selectedDocType = '';

  const form = el('form', 'row-end');
  const input = el('input');
  input.type = 'search';
  input.required = true;
  input.placeholder = 'Rechercher (même recherche qu’avant un échange)';
  const search = el('button', 'primary', 'Rechercher');
  search.type = 'submit';
  const addToggle = el('button', 'ghost', 'Ajouter un document');
  addToggle.type = 'button';
  form.append(input, search, addToggle);
  wrap.append(form);

  const timeBar = el('div', 'bitemporal-row');
  const timeGroup = el('div', 'filters');
  timeGroup.setAttribute('role', 'group');
  timeGroup.setAttribute('aria-label', 'Vue temporelle de la base de connaissance');
  const nowBtn = el('button', 'chip-toggle', 'Maintenant');
  nowBtn.type = 'button';
  nowBtn.setAttribute('aria-pressed', 'true');
  const dayBtn = el('button', 'chip-toggle', '-24 h');
  dayBtn.type = 'button';
  dayBtn.setAttribute('aria-pressed', 'false');
  const weekBtn = el('button', 'chip-toggle', '-7 j');
  weekBtn.type = 'button';
  weekBtn.setAttribute('aria-pressed', 'false');
  const dateLabel = el('label', 'sr-only', 'Date historique pour la connaissance');
  dateLabel.htmlFor = 'knowledge-asof-input';
  const dateInput = el('input');
  dateInput.type = 'datetime-local';
  dateInput.id = 'knowledge-asof-input';
  dateInput.className = 'bitemporal-input';

  const banner = el('p', 'banner bitemporal-banner');
  banner.setAttribute('role', 'status');
  banner.hidden = true;

  const updateTime = (mode, iso) => {
    selectedAsOf = iso;
    nowBtn.setAttribute('aria-pressed', String(mode === 'now'));
    dayBtn.setAttribute('aria-pressed', String(mode === '24h'));
    weekBtn.setAttribute('aria-pressed', String(mode === '7d'));
    dateInput.value = iso ? toLocalInputValue(iso) : '';
    if (iso) {
      banner.textContent = `Vue historique au ${stamp(iso)} (lecture seule — retrait masqué).`;
      banner.hidden = false;
    }
    else {
      banner.textContent = '';
      banner.hidden = true;
    }
  };
  nowBtn.addEventListener('click', () => updateTime('now', null));
  dayBtn.addEventListener('click', () => updateTime('24h', new Date(Date.now() - 86_400_000).toISOString()));
  weekBtn.addEventListener('click', () => updateTime('7d', new Date(Date.now() - 7 * 86_400_000).toISOString()));
  dateInput.addEventListener('change', () => {
    if (!dateInput.value) { updateTime('now', null); return; }
    const parsed = new Date(dateInput.value);
    if (Number.isFinite(parsed.getTime())) updateTime('custom', parsed.toISOString());
  });
  timeGroup.append(nowBtn, dayBtn, weekBtn, dateLabel, dateInput);
  timeBar.append(timeGroup);

  const facetGroup = el('div', 'filters');
  facetGroup.setAttribute('role', 'group');
  facetGroup.setAttribute('aria-label', 'Filtrer par type de document Argos');
  const facetButtons = [];
  for (const facet of DOC_TYPE_FACETS) {
    const btn = el('button', 'chip-toggle', facet.label);
    btn.type = 'button';
    btn.setAttribute('aria-pressed', String(facet.id === ''));
    btn.addEventListener('click', () => {
      selectedDocType = facet.id;
      facetButtons.forEach(({ button, id }) => button.setAttribute('aria-pressed', String(id === selectedDocType)));
      const query = input.value.trim();
      if (query) runSearch(query, selectedAsOf, selectedDocType, results, search);
    });
    facetButtons.push({ button: btn, id: facet.id });
    facetGroup.append(btn);
  }
  wrap.append(timeBar, facetGroup, banner);

  const results = el('div');
  results.append(empty('Recherchez pour voir ce qu’un échange verrait.',
    'Les passages affichés sont ceux qu’une conversation retrouverait, avec les mêmes seuils.'));
  wrap.append(results);

  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const query = input.value.trim();
    if (query) runSearch(query, selectedAsOf, selectedDocType, results, search);
  });
  addToggle.addEventListener('click', () => openAddPanel(wrap));

  return wrap;
}

async function runSearch(query, asOf, docType, host, button) {
  await busy(button, async () => {
    host.replaceChildren(el('p', 'state loading', 'Recherche…'));
    try {
      const qs = new URLSearchParams({ query });
      if (asOf) qs.set('asOf', asOf);
      if (docType) qs.append('docType', docType);
      const matches = await api(`${BASE}?${qs.toString()}`);
      renderResults(matches, host, Boolean(asOf));
    }
    catch (error) {
      if (error.status === 404) { host.replaceChildren(disabledMessage()); return; }
      host.replaceChildren(empty('La recherche a échoué.'));
      report(error);
    }
  });
}

function renderResults(matches, host, readOnly) {
  if (!matches.length) {
    host.replaceChildren(empty('Aucun passage assez proche de la recherche.',
      'Un passage sans rapport vaut moins que pas de passage du tout : le seuil l’a écarté, comme il l’écarterait avant un échange réel.'));
    return;
  }
  const list = el('div', 'stack');
  matches.forEach((match) => list.append(matchCard(match, list, readOnly)));
  host.replaceChildren(list);
}

function matchCard(match, list, readOnly) {
  const card = el('div', 'card');
  const header = el('header');
  header.append(el('h3', null, excerpt(match.text, 80)));
  const docType = match.metadata?.argos_doc_type;
  if (docType) {
    header.append(el('span', 'chip', DOC_TYPE_LABELS[docType] ?? docType));
  }
  if (match.score != null) header.append(el('span', 'time', match.score.toFixed(2)));
  card.append(header);
  card.append(el('p', null, match.text));
  card.append(el('p', 'hint provenance', provenance(match.metadata ?? {})));
  if (match.metadata && Object.keys(match.metadata).length) {
    const chips = el('div', 'chips');
    Object.entries(match.metadata).forEach(([key, value]) => chips.append(el('code', 'chip', `${key} : ${value}`)));
    card.append(chips);
  }
  if (!readOnly) {
    const actions = el('div', 'card-actions');
    const remove = el('button', 'ghost danger', 'Retirer');
    remove.type = 'button';
    remove.setAttribute('aria-label', `Retirer : ${excerpt(match.text, 40)}`);
    remove.addEventListener('click', () => busy(remove, () => removeMatch(match, card, list)));
    actions.append(remove);
    card.append(actions);
  }
  return card;
}

async function removeMatch(match, card, list) {
  const confirmed = await confirmAction({
    title: 'Confirmer le retrait',
    accept: 'Retirer',
    lines: [
      ['Document', excerpt(match.text, 160)],
      ['Effet', 'Ce passage ne sera plus injecté avant aucun échange futur.'],
    ],
  });
  if (!confirmed) return;
  try {
    await api(BASE, { method: 'DELETE', body: [match.id] });
    toast('Document retiré.');
    card.remove();
    if (!list.children.length) {
      list.replaceWith(empty('Aucun passage assez proche de la recherche.'));
    }
  }
  catch (error) { report(error); }
}

function openAddPanel(host) {
  if (host.querySelector('.knowledge-add')) return;
  // Réutilise le traitement visuel de .invoke (bordure, en-tête) et l'espacement de .stack :
  // aucune règle CSS dédiée à ajouter pour un second panneau qui a la même forme.
  const panelEl = el('section', 'knowledge-add invoke stack');
  const head = el('header');
  head.append(el('h4', null, 'Ajouter un document'), closeButton(panelEl));
  panelEl.append(head);

  const text = el('textarea');
  text.rows = 4;
  text.required = true;
  text.placeholder = 'Texte du document';
  const metadata = el('textarea');
  metadata.rows = 2;
  metadata.spellcheck = false;
  metadata.placeholder = 'Métadonnées JSON (facultatif), ex. {"source": "runbook"}';

  const submit = el('button', 'primary', 'Ajouter');
  submit.type = 'button';
  submit.addEventListener('click', () => {
    const content = text.value.trim();
    if (!content) return;
    let parsedMetadata;
    try {
      parsedMetadata = parseMetadata(metadata.value);
    }
    catch (error) {
      report(error);
      return;
    }
    busy(submit, async () => {
      try {
        const ids = await api(BASE, { method: 'POST', body: [{ text: content, metadata: parsedMetadata }] });
        toast(`Document ajouté (${ids[0]}).`);
        panelEl.remove();
      }
      catch (error) {
        if (error.status === 404) { panelEl.replaceWith(disabledMessage()); return; }
        report(error);
      }
    });
  });

  panelEl.append(text, metadata, submit);
  host.insertBefore(panelEl, host.children[1]);
  text.focus();
}

function parseMetadata(raw) {
  if (!raw.trim()) return null;
  try {
    const value = JSON.parse(raw);
    if (!value || Array.isArray(value) || typeof value !== 'object') throw new Error();
    return value;
  }
  catch {
    throw new Error('Les métadonnées doivent être un objet JSON.');
  }
}

function disabledMessage() {
  return empty('Base de connaissance désactivée.',
    'kex.agent.knowledge.enabled vaut false : aucun passage n’est injecté avant un échange.');
}

/** Même geste que les panneaux d'outil MCP : refermable sans dépendre d'un nouveau rendu. */
function closeButton(panelEl) {
  const close = el('button', 'ghost', 'Fermer');
  close.type = 'button';
  close.addEventListener('click', () => panelEl.remove());
  return close;
}

/**
 * Un document versé l'est par un opérateur authentifié, que le serveur nomme ; il n'est pas vérifié
 * pour autant. Un document antérieur à cette traçabilité le dit au lieu d'inventer un auteur.
 */
export function provenance(metadata) {
  const who = metadata.ingestedBy
    ? `Versé par ${metadata.ingestedBy}${metadata.ingestedAt ? ` le ${stamp(metadata.ingestedAt)}` : ''}`
    : 'Versé avant la traçabilité : auteur non enregistré';
  const observed = metadata.observedAt ? `observé le ${stamp(metadata.observedAt)}` : 'date d’observation non rendue';
  return `${who} · ${observed} · document d’opérateur, contenu non vérifié`;
}

const excerpt = (text, max) => (text.length > max ? `${text.slice(0, max)}…` : text);
