// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Ce qui décide de chaque échange : le fournisseur, le modèle, le trajet des prompts et les
// plafonds. En lecture seule — le client du modèle est câblé au démarrage du contexte, un champ
// modifiable ici accepterait une valeur que l'échange suivant ignorerait.

import {
  $, api, definition, el, empty, errorState, openDrawer, registerDrawer, render, setParams,
  sortable, stateTag,
} from './core.js';

const KEY_STATES = {
  true: { state: 'OK', label: 'Configurée' },
  false: { state: 'ERROR', label: 'Absente' },
};

let hintCounter = 0;

function accessibleHint(label, detail) {
  const wrap = el('span', 'inline');
  const id = `llm-hint-${++hintCounter}`;
  const value = el('span', 'unmeasured', label);
  value.tabIndex = 0;
  value.setAttribute('aria-describedby', id);
  const hint = el('span', 'sr-only', detail);
  hint.id = id;
  wrap.append(value, hint);
  return wrap;
}

/**
 * Une valeur non configurée n'est pas une valeur nulle : c'est le défaut du fournisseur qui
 * s'applique, et afficher « 0 » ou « — » ferait croire à une limite qu'on n'a pas posée.
 */
function orDefault(value, format = String) {
  if (value === null || value === undefined) {
    return accessibleHint('défaut du fournisseur',
      'Aucune valeur configurée ici : c’est le fournisseur qui tranche.');
  }
  return el('span', 'mono', format(value));
}

/** Ce que l'agent n'a pas su lire ne s'affiche pas vide : vide se lirait « rien ». */
function unread(detail) {
  return accessibleHint('non lu', detail);
}

function isoDuration(value) {
  const match = /^PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?$/.exec(value || '');
  if (!match) return value || '—';
  const [, hours, minutes, seconds] = match;
  return [hours && `${hours} h`, minutes && `${minutes} min`, seconds && `${Number(seconds)} s`]
    .filter(Boolean).join(' ') || '0 s';
}

function apiKeyRow(data) {
  const wrap = el('span', 'inline');
  const mark = KEY_STATES[data.apiKeyPresent]
    // `null` n'est pas `false` : « pas su regarder » ne s'affiche pas « pas de clé ».
    ?? { state: 'UNKNOWN', label: 'Non vérifiable' };
  wrap.append(stateTag(mark.state, mark.label));
  if (data.apiKeyVariable) wrap.append(el('span', 'mono muted', data.apiKeyVariable));
  return wrap;
}

function provider(data) {
  const wrap = el('span', 'inline');
  wrap.append(el('strong', null, data.label));
  // La valeur brute en plus du nom lisible, quand elle apporte quelque chose : « openai » à côté
  // d'« OpenRouter » dit ce qu'il faut poser dans KEX_AGENT_LLM_PROVIDER, « anthropic » à côté
  // d'« Anthropic » n'est que du bruit.
  if (data.provider.toLowerCase() !== data.label.toLowerCase()) {
    wrap.append(el('span', 'mono muted', data.provider));
  }
  // Un serveur local compatible OpenAI n'est pas un intermédiaire : rien n'y transite par un tiers.
  if (data.gateway && !data.local) wrap.append(stateTag('WARNING', 'Intermédiaire'));
  else if (data.local) wrap.append(stateTag('OK', 'Local'));
  return wrap;
}

function endpoint(data) {
  if (data.baseUrl) return el('span', 'mono', data.baseUrl);
  return el('span', null, 'Appel direct chez le fournisseur');
}

function toolLimit(data) {
  if (data.maxToolCalls === null || data.maxToolCalls === undefined) {
    return unread('Aucun plafond configuré : un modèle qui boucle tourne jusqu’au délai maximal.');
  }
  const wrap = el('span', 'inline');
  wrap.append(el('span', 'mono', `${data.maxToolCalls} par échange`));
  if (data.onToolLimitExceeded) {
    wrap.append(el('span', 'muted', `au-delà : ${data.onToolLimitExceeded}`));
  }
  return wrap;
}

/* ── Catalogue de la passerelle ────────────────────────────────────────── */

const TOOL_STATES = {
  true: { state: 'OK', label: 'Outils' },
  false: { state: 'ERROR', label: 'Sans outils' },
};

/**
 * Trois valeurs et non deux. Un modèle dont la passerelle n'annonce pas les paramètres n'est pas
 * un modèle sans outils : le marquer « Sans outils » écarterait de l'écran un modèle utilisable.
 */
function toolTag(supported) {
  const mark = TOOL_STATES[supported] ?? { state: 'UNKNOWN', label: 'Non annoncé' };
  return stateTag(mark.state, mark.label);
}

function catalogue(data, filter) {
  if (data.unavailable) {
    return empty('Catalogue indisponible.', data.unavailable);
  }
  const wrap = el('div');
  wrap.append(el('p', 'hint', 'Cet agent ne peut rien faire sans appel d’outils : un modèle qui '
    + 'n’en est pas capable le rendra muet. Le catalogue est celui que la passerelle publie, il '
    + 'n’est pas vérifié ici.'));

  const needle = filter.trim().toLowerCase();
  const shown = needle ? data.models.filter((model) =>
    `${model.id} ${model.name || ''}`.toLowerCase().includes(needle)) : data.models;

  if (!shown.length) {
    wrap.append(empty('Aucun modèle ne correspond.', `${data.models.length} modèle(s) publiés.`));
    return wrap;
  }

  const table = el('table', 'grid');
  const head = el('thead');
  const headRow = el('tr');
  ['Modèle', 'Contexte', 'Outils'].forEach((label) => headRow.append(el('th', null, label)));
  head.append(headRow);
  table.append(head);

  const body = el('tbody');
  for (const model of shown) {
    const line = el('tr');
    const name = el('td');
    // La cellule mêle identifiant, pastille et nom : sans clé, le tri porterait sur tout ça.
    name.dataset.sort = model.id;
    name.append(el('span', 'mono', model.id));
    if (model.selected) name.append(stateTag('OK', 'Retenu'));
    if (model.name && model.name !== model.id) name.append(el('div', 'muted', model.name));
    line.append(name);
    const context = el('td', 'mono', model.contextLength
      ? `${Number(model.contextLength).toLocaleString('fr-FR')} jetons`
      : '—');
    // L'espace fine du format français casserait le tri numérique : la clé brute est à côté.
    if (model.contextLength) context.dataset.sort = String(model.contextLength);
    line.append(context);
    const tools = el('td');
    tools.append(toolTag(model.toolCalling));
    line.append(tools);
    body.append(line);
  }
  table.append(body);

  const scroll = el('div', 'scroll-x');
  scroll.append(sortable(table));
  wrap.append(scroll);
  wrap.append(el('p', 'hint', `${shown.length} modèle(s) sur ${data.models.length}.`));
  return wrap;
}

async function openCatalogue() {
  openDrawer('Modèles de la passerelle', el('p', 'state loading', 'Lecture du catalogue…'));
  try {
    const data = await api('/api/agent/llm/models');
    const panel = el('div');
    const search = el('input');
    search.type = 'search';
    search.placeholder = 'Filtrer par identifiant ou par nom';
    search.setAttribute('aria-label', 'Filtrer les modèles');
    const list = el('div');
    // Filtrage local : le catalogue est déjà là, et une requête par caractère saisi ferait payer
    // la passerelle pour ce que le navigateur sait faire.
    search.addEventListener('input', () => list.replaceChildren(catalogue(data, search.value)));
    list.append(catalogue(data, ''));
    if (!data.unavailable) panel.append(search);
    panel.append(list);
    openDrawer('Modèles de la passerelle', panel);
  } catch (error) {
    openDrawer('Modèles de la passerelle', errorState(error, openCatalogue));
  }
}

const CIRCUIT_STATES = {
  CLOSED: { state: 'OK', label: 'Fermé' },
  HALF_OPEN: { state: 'WARNING', label: 'Semi-ouvert' },
  OPEN: { state: 'ERROR', label: 'Ouvert' },
};

function routingSummary(routing) {
  const details = el('details');
  details.open = true;
  details.append(el('summary', null, 'Routage multi-modèles (routes, capacités et disjoncteurs)'));
  const stack = el('div', 'stack');

  const routeEntries = Object.entries(routing.routes || {});
  if (routeEntries.length) {
    const routeList = el('ul', 'stack');
    routeEntries.forEach(([task, list]) => routeList.append(el('li', 'mono', `${task} : ${(list || []).join(' → ')}`)));
    stack.append(definition('Routes actives', routeList));
  }
  if ((routing.allowedPrivateHosts || []).length) {
    stack.append(definition('Hôtes privés autorisés (localOnly)',
      el('span', 'mono', routing.allowedPrivateHosts.join(', '))));
  }
  if (routing.canary?.active) {
    const rate = `${Math.round(Number(routing.canary.ratio || 0) * 100)} %`;
    const tenants = (routing.canary.tenants || []).length ? routing.canary.tenants.join(', ') : 'tous locataires';
    const tasks = (routing.canary.tasks || []).length ? routing.canary.tasks.join(', ') : 'toutes tâches';
    stack.append(definition('Canary actif',
      el('span', 'mono', `${routing.canary.endpoint} · ${rate} · ${tenants} · ${tasks}`)));
  }
  if (routing.shadow?.enabled) {
    const sample = `${Math.round(Number(routing.shadow.sampleRate || 0) * 100)} %`;
    const tasks = (routing.shadow.tasks || []).length ? routing.shadow.tasks.join(', ') : 'toutes tâches';
    stack.append(definition('Shadow Mode A',
      el('span', 'mono', `${routing.shadow.endpoint} · échantillon ${sample} · ${tasks}`)));
  }
  const TIER_LABELS = {
    SMALL_LOCAL: { label: 'SMALL_LOCAL', detail: '2 résumés, 3 compétences, 1 500 car./comp.' },
    MID: { label: 'MID', detail: '5 résumés, 5 compétences, 3 000 car./comp.' },
    FRONTIER: { label: 'FRONTIER', detail: '5 résumés, 5 compétences, 3 000 car./comp., en-tête compact' },
  };

  (routing.endpoints || []).forEach((ep) => {
    const row = el('div', 'confirm-row');
    const circuit = CIRCUIT_STATES[ep.circuitState] || { state: 'UNKNOWN', label: ep.circuitState || 'Inconnu' };
    const tierInfo = TIER_LABELS[ep.tier] || TIER_LABELS.MID;
    const caps = [
      ep.toolCalling ? 'Outils' : 'Sans outils',
      ep.structuredOutput ? 'JSON' : 'Texte libre',
      ep.streaming ? 'Stream' : 'Bloquant',
      ep.maxContextTokens ? `Ctx ${ep.maxContextTokens}` : null,
    ].filter(Boolean).join(' · ');
    const tierChip = el('span', `chip tier-chip tier-${(ep.tier || 'MID').toLowerCase()}`, `Palier ${tierInfo.label}`);
    const tierHintId = `llm-hint-${++hintCounter}`;
    const tierHint = el('span', 'sr-only', tierInfo.detail);
    tierHint.id = tierHintId;
    tierChip.tabIndex = 0;
    tierChip.setAttribute('aria-describedby', tierHintId);
    row.append(
      el('span', 'label mono', ep.name),
      stateTag(circuit.state, `Disjoncteur : ${circuit.label}`),
      tierChip,
      tierHint,
      el('span', 'value muted', `${ep.provider} / ${ep.model} · ${caps}`),
    );
    stack.append(row);
  });
  if ((routing.recentShadowSamples || []).length) {
    const sampleList = el('ul', 'stack');
    routing.recentShadowSamples.slice(0, 5).forEach((s) => sampleList.append(el('li', 'mono',
      `${s.task} : ${s.primaryEndpoint} (${s.primaryLatencyMillis} ms) vs shadow ${s.shadowEndpoint} (${s.shadowLatencyMillis} ms${s.shadowError ? `, erreur ${s.shadowError}` : ''})`)));
    stack.append(definition('Comparaisons shadow (Mode A)', sampleList));
  }
  details.append(stack);
  return details;
}

/* ── Vue ───────────────────────────────────────────────────────────────── */

export async function view() {
  await render($('#llm-config'), () => api('/api/agent/llm'), (data) => {
    const wrap = el('div');
    // Les avertissements en tête : ce qu'une configuration coûte se lit avant ce qu'elle contient.
    data.warnings?.forEach((warning) => wrap.append(el('p', 'banner', warning)));

    wrap.append(definition('Fournisseur', provider(data)));
    wrap.append(definition('Modèle', data.model
      ? el('span', 'mono', data.model)
      : unread('Le fournisseur retenu n’est pas lu par cet écran.')));
    wrap.append(definition('Point d’accès', endpoint(data)));
    wrap.append(definition('Clé d’API', apiKeyRow(data)));
    wrap.append(definition('Plafond de sortie', orDefault(data.maxTokens, (raw) => `${raw} jetons`)));
    wrap.append(definition('Température', orDefault(data.temperature)));
    wrap.append(definition('Appels d’outils', toolLimit(data)));
    wrap.append(definition('Délai maximal d’un échange',
      el('span', 'mono', isoDuration(data.requestTimeout))));
    wrap.append(definition('Mémoire de conversation',
      el('span', 'mono', `${data.maxHistoryMessages} messages`)));
    wrap.append(definition('Journalisation des échanges', data.logInteractions
      ? stateTag('WARNING', 'Active — prompts et réponses dans les journaux')
      : stateTag('OK', 'Inactive')));
    wrap.append(definition('Modèle d’embeddings', data.embeddingProvider === 'none'
      ? el('span', null, 'Éteint')
      : el('span', 'mono', data.embeddingProvider)));
    wrap.append(definition('Base de connaissance',
      el('span', null, data.knowledgeEnabled ? 'Activée' : 'Désactivée')));

    if (data.routing) {
      wrap.append(routingSummary(data.routing));
    }

    // Le catalogue n'est proposé que là où il existe : sur un appel direct à Anthropic, le
    // bouton n'ouvrirait qu'un panneau expliquant qu'il n'y a rien à lire. Un serveur local en a un.
    if (data.gateway) {
      const open = el('button', 'ghost', data.local ? 'Modèles disponibles sur le serveur local' : 'Modèles disponibles sur la passerelle');
      open.type = 'button';
      open.id = 'open-llm-models';
      // Par l'adresse et non par un appel direct : c'est ce qui rend le bouton Retour capable de
      // refermer le panneau, comme pour ceux de la supervision.
      open.addEventListener('click', () => setParams({ modeles: '1' }, true));
      const actions = el('p');
      actions.append(open);
      wrap.append(actions);
    }

    if (data.systemPrompt) {
      const details = el('details', 'advanced');
      details.append(el('summary', null, 'Prompt système'));
      details.append(el('pre', 'dump prose', data.systemPrompt));
      wrap.append(details);
    }
    return wrap;
  });
}

export function wire() {
  registerDrawer('modeles', openCatalogue);
  $('#refresh-llm').addEventListener('click', view);
}
