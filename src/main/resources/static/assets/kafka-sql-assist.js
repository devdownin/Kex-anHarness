// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Panneau gouverné d'assistance Flink SQL (POST /api/agent/kafka/sql/assist).
// Construit une seule fois comme le panneau Connaissance pour ne jamais effacer la saisie en
// cours lors des rafraîchissements de la vue Intégrations.

import { $, api, busy, el, empty, errorState, report, stateTag, toast } from './core.js';
import {
  DIALECTS, buildRequestPayload, dialectLabel, formatRoutingSummary, formatTopicsContext, validationBadge,
} from './kafka-sql-assist-view.js';

const ENDPOINT = '/api/agent/kafka/sql/assist';

let observedTopics = [];
let prefillButton = null;
let conversationId = null;

export function setObservedTopics(topics) {
  observedTopics = Array.isArray(topics) ? topics : [];
  syncPrefillButton();
}

function syncPrefillButton() {
  if (!prefillButton) return;
  const hasTopics = observedTopics.length > 0;
  prefillButton.disabled = !hasTopics;
  prefillButton.title = hasTopics
    ? 'Ajouter les noms des topics observés dans le contexte catalogue'
    : 'Aucun topic observé chargé pour l’instant';
}

export function panel() {
  const host = $('#kafka-sql-assist');
  if (!host || host.firstChild) return;
  host.replaceChildren(build());
}

function build() {
  const wrap = el('div', 'stack');

  const form = el('form', 'stack');
  const controls = el('div', 'sql-assist-row');

  const dialectField = el('div', 'field');
  const dialectLabelNode = el('label', null, 'Dialecte');
  dialectLabelNode.htmlFor = 'kafka-sql-dialect';
  const dialectSelect = el('select');
  dialectSelect.id = 'kafka-sql-dialect';
  for (const item of DIALECTS) {
    const option = document.createElement('option');
    option.value = item.id;
    option.textContent = item.label;
    dialectSelect.append(option);
  }
  dialectField.append(dialectLabelNode, dialectSelect);
  controls.append(dialectField);
  form.append(controls);

  const questionLabel = el('label', null, 'Besoin SQL (lecture seule)');
  questionLabel.htmlFor = 'kafka-sql-question';
  const questionInput = el('textarea');
  questionInput.id = 'kafka-sql-question';
  questionInput.rows = 3;
  questionInput.maxLength = 4000;
  questionInput.required = true;
  questionInput.placeholder = 'Ex. Compter les commandes par statut sur une fenêtre tumbling de 5 minutes depuis le topic orders.';
  form.append(questionLabel, questionInput);

  const advanced = el('details', 'advanced');
  const summary = el('summary', null, 'Contexte catalogue optionnel (tables, colonnes, watermark)');
  advanced.append(summary);

  const catalogLabel = el('label', null, 'Schéma ou contexte disponible');
  catalogLabel.htmlFor = 'kafka-sql-catalog';
  const catalogInput = el('textarea');
  catalogInput.id = 'kafka-sql-catalog';
  catalogInput.rows = 4;
  catalogInput.maxLength = 12000;
  catalogInput.placeholder = 'Ex. Table orders (order_id STRING, status STRING, event_time TIMESTAMP(3), WATERMARK FOR event_time AS event_time - INTERVAL \'5\' SECOND)';

  prefillButton = el('button', 'ghost', 'Insérer les topics observés');
  prefillButton.type = 'button';
  prefillButton.id = 'kafka-sql-prefill-topics';
  syncPrefillButton();
  prefillButton.addEventListener('click', () => {
    const snippet = formatTopicsContext(observedTopics);
    if (!snippet) return;
    const current = catalogInput.value.trim();
    if (!current.includes(snippet)) {
      catalogInput.value = current ? `${current}\n\n${snippet}` : snippet;
    }
    toast('Topics observés ajoutés au contexte.');
  });

  const catalogActions = el('div', 'row-end');
  catalogActions.append(prefillButton);
  advanced.append(catalogLabel, catalogInput, catalogActions);
  form.append(advanced);

  const submitButton = el('button', 'primary', 'Générer la requête');
  submitButton.type = 'submit';
  submitButton.id = 'kafka-sql-submit';

  const resetButton = el('button', 'ghost', 'Nouvelle demande');
  resetButton.type = 'button';
  resetButton.id = 'kafka-sql-reset';

  const actions = el('div', 'row-end');
  actions.append(resetButton, submitButton);
  form.append(actions);
  wrap.append(form);

  const output = el('div');
  output.id = 'kafka-sql-output';
  output.setAttribute('aria-live', 'polite');
  output.append(empty(
    'Aucune requête générée pour l’instant.',
    'Le modèle propose le SQL et ses incertitudes sans aucun outil actif ; seul le serveur appelle le validateur configuré.',
  ));
  wrap.append(output);

  const runAssist = async () => {
    const check = buildRequestPayload({
      question: questionInput.value,
      dialect: dialectSelect.value,
      catalogContext: catalogInput.value,
      conversationId,
    });
    if (!check.ok) {
      output.replaceChildren(el('p', 'banner danger', check.error));
      return;
    }
    await busy(submitButton, async () => {
      output.replaceChildren(el('p', 'state loading', 'Génération et vérification en cours…'));
      try {
        const result = await api(ENDPOINT, { method: 'POST', body: check.payload });
        conversationId = result?.conversationId || null;
        output.replaceChildren(renderResponse(result));
      } catch (error) {
        output.replaceChildren(errorState(error, runAssist));
        if (error.status !== 401) report(error);
      }
    });
  };

  form.addEventListener('submit', (event) => {
    event.preventDefault();
    runAssist();
  });

  resetButton.addEventListener('click', () => {
    conversationId = null;
    questionInput.value = '';
    catalogInput.value = '';
    output.replaceChildren(empty(
      'Nouvelle demande prête.',
      'La conversation précédente a été réinitialisée côté console.',
    ));
    questionInput.focus();
  });

  return wrap;
}

function renderResponse(result) {
  const badge = validationBadge(result?.validationStatus, result?.validated);
  const card = el('article', 'card');
  card.dataset.state = badge.state;

  const head = el('header');
  head.append(el('h3', null, dialectLabel(result?.dialect)));
  head.append(stateTag(badge.state, badge.label));
  if (result?.attempts != null) {
    head.append(el('span', 'time', `${result.attempts} tentative${result.attempts > 1 ? 's' : ''}`));
  }
  card.append(head);

  if (result?.sql) {
    const codeWrap = el('div', 'code-wrap');
    const codeHead = el('div', 'code-head');
    codeHead.append(el('span', 'code-lang', dialectLabel(result.dialect)));
    const copy = el('button', 'code-copy', 'Copier');
    copy.type = 'button';
    copy.addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(result.sql);
        toast('Requête SQL copiée.');
      } catch {
        toast('Copie automatique indisponible dans ce navigateur.', 'error');
      }
    });
    codeHead.append(copy);

    const pre = el('pre', 'code-block');
    pre.append(el('code', null, result.sql));
    codeWrap.append(codeHead, pre);
    card.append(codeWrap);
  } else {
    card.append(el('p', 'banner danger', 'Aucune requête SQL produite par le modèle.'));
  }

  if (result?.explanation) {
    card.append(el('p', null, result.explanation));
  }

  if (result?.validationOutput) {
    const bannerClass = result.validationStatus === 'INVALID'
      ? 'banner danger'
      : result.validationStatus === 'UNAVAILABLE'
        ? 'banner'
        : 'hint';
    card.append(el('p', bannerClass, result.validationOutput));
  }

  if (Array.isArray(result?.uncertainties) && result.uncertainties.length) {
    card.append(el('strong', null, 'Incertitudes signalées'));
    const list = el('ul', 'sql-uncertainties');
    for (const item of result.uncertainties) {
      list.append(el('li', null, item));
    }
    card.append(list);
  }

  if (result?.nextAction) {
    card.append(el('p', 'hint', result.nextAction));
  }

  const routing = formatRoutingSummary(result?.routing);
  if (routing) {
    const chips = el('div', 'chips');
    chips.append(el('span', 'chip', routing.label));
    if (routing.fallback) chips.append(el('span', 'chip', 'Bascule appliquée'));
    card.append(chips);
  }

  return card;
}
