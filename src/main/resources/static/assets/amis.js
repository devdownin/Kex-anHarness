// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Vue Supervision AMIS (§18) : chargée dynamiquement à la demande via import('./amis.js')
// afin de ne peser aucun octet sur le temps de démarrage des autres écrans du Control Center.

import {
  $, ago, busy, confirmAction, currentIdentity, el, empty, featureApi, featureEnabled, hasRole,
  isAbortError, openDrawer, params, report, setParams, skeleton, stamp, toast, unavailableFeature,
  viewSignal,
} from './core.js';
import {
  DSL_STEPS, PROMQL_PRESETS, SEVERITY_TONES, badgeForHealth, badgeForReconciliation,
  badgeForSuppression, dslStepState, evaluateFourEyesPromotion, formatOutboxLag,
  summarizePromqlResult,
} from './amis-model.js';

const TABS = ['sources', 'alerts', 'quarantine', 'parsers'];
let wired = false;
let activeTab = 'sources';
let cachedSources = [];
let lastDryRunPayload = null;

function pill(text, tone = 'neutral') {
  const node = el('span', 'amis-pill', text);
  node.dataset.tone = tone;
  return node;
}

function roleGuardedButton(label, className, allowed, missingRole, handler) {
  const btn = el('button', className, label);
  btn.type = 'button';
  if (!allowed) {
    btn.disabled = true;
    btn.title = `Action réservée au rôle ${missingRole}`;
    return btn;
  }
  btn.addEventListener('click', handler);
  return btn;
}

function makeTable(captionText, columns, rows) {
  const wrap = el('div', 'amis-table-wrap');
  wrap.tabIndex = 0;
  wrap.setAttribute('role', 'region');
  wrap.setAttribute('aria-label', captionText);
  const table = el('table', 'amis-table');
  const caption = el('caption', 'sr-only', captionText);
  const thead = document.createElement('thead');
  const headRow = document.createElement('tr');
  for (const col of columns) headRow.append(el('th', null, col));
  thead.append(headRow);
  const tbody = document.createElement('tbody');
  for (const row of rows) tbody.append(row);
  table.append(caption, thead, tbody);
  wrap.append(table);
  return wrap;
}

function td(label, content) {
  const cell = document.createElement('td');
  cell.dataset.label = label;
  if (content instanceof Node) cell.append(content);
  else cell.textContent = content ?? '—';
  return cell;
}

/* ── Bandeau synthétique AMIS (Vue Monitoring + Centre d'opérations) ─── */

export async function overviewHealthStrip(selector = '#overview-amis-strip') {
  const host = $(selector);
  if (!host) return;
  if (!(await featureEnabled('amis'))) {
    host.hidden = true;
    return;
  }
  try {
    const health = await featureApi('amis', '/api/v1/monitoring/health', { signal: viewSignal() });
    const lag = formatOutboxLag(health.outboxPendingCount, health.outboxOldestAgeSeconds);
    host.hidden = false;
    const left = el('div', 'amis-source-meta');
    left.append(
      el('strong', null, 'Supervision AMIS'),
      pill(health.status === 'UP' ? 'Sain' : 'Dégradé', health.status === 'UP' ? 'ok' : 'warn'),
      el('span', null, `${health.totalSources || 0} source(s)`),
      el('span', null, `${health.openQuarantineCount || 0} en quarantaine`),
      pill(lag.text, lag.tone),
    );
    const link = el('a', 'ghost compact', 'Ouvrir Supervision AMIS');
    link.href = '#/monitoring';
    host.replaceChildren(left, link);
  } catch (error) {
    if (!isAbortError(error)) host.hidden = true;
  }
}

async function renderHealthStrip(signal) {
  const host = $('#amis-health-strip');
  if (!host) return;
  try {
    const h = await featureApi('amis', '/api/v1/monitoring/health', { signal });
    const lag = formatOutboxLag(h.outboxPendingCount, h.outboxOldestAgeSeconds);
    const metric = (label, value) => {
      const box = el('span', 'amis-health-metric');
      box.append(el('span', null, label), el('b', null, String(value)));
      return box;
    };
    host.replaceChildren(
      el('strong', null, 'Santé AMIS'),
      pill(h.status === 'UP' ? 'Opérationnel' : 'Dégradé', h.status === 'UP' ? 'ok' : 'warn'),
      metric('Sources :', h.totalSources || 0),
      metric('UP :', h.sourcesByState?.UP || 0),
      metric('DOWN :', h.sourcesByState?.DOWN || 0),
      metric('Quarantaine :', h.openQuarantineCount || 0),
      metric('Rejets :', h.recentRejectionsCount || 0),
      pill(lag.text, lag.tone),
    );
  } catch (error) {
    if (!isAbortError(error)) {
      host.replaceChildren(el('span', 'hint', `Santé AMIS indisponible : ${error.message}`));
    }
  }
}

/* ── Onglet 1 : Sources & Santé + Console PromQL diagnostique ────────── */

async function loadSourcesTab(signal) {
  const host = $('#amis-sources-host');
  if (!host) return;
  host.replaceChildren(skeleton('cards', 'Chargement des sources AMIS…'));
  const [canAdmin, canOperate] = await Promise.all([
    hasRole('MONITORING_ADMIN'),
    hasRole('MONITORING_OPERATOR', 'MONITORING_ADMIN'),
  ]);
  const createBtn = $('#amis-open-create-source');
  if (createBtn) {
    createBtn.disabled = !canAdmin;
    createBtn.title = canAdmin ? 'Enregistrer une source Prometheus ou Alertmanager' : 'Rôle MONITORING_ADMIN requis';
  }

  try {
    const sources = await featureApi('amis', '/api/v1/monitoring/sources', { signal });
    cachedSources = sources || [];
    syncPromqlSourceSelect(canOperate);
    if (!cachedSources.length) {
      host.replaceChildren(empty(
        'Aucune source de supervision enregistrée pour ce locataire.',
        'Ajoutez un serveur Prometheus (Pull) ou Alertmanager / Webhook (Push) pour démarrer la collecte.',
        canAdmin ? { label: 'Nouvelle source', onClick: () => $('#amis-source-dialog')?.showModal() } : null,
      ));
      return;
    }

    const healthEntries = await Promise.all(cachedSources.map(async (src) => {
      try {
        return [src.id, await featureApi('amis', `/api/v1/monitoring/sources/${encodeURIComponent(src.id)}/health`, { signal })];
      } catch {
        return [src.id, null];
      }
    }));
    const healthById = new Map(healthEntries);
    const grid = el('div', 'amis-cards-grid');

    for (const src of cachedSources) {
      const h = healthById.get(src.id);
      const hb = badgeForHealth(h?.state || 'UNKNOWN');
      const card = el('article', 'amis-source-card');
      const head = el('div', 'amis-source-head');
      const titleWrap = el('div');
      titleWrap.append(
        el('h3', 'amis-source-title', src.name),
        el('span', 'hint', `${src.sourceKey} · ${src.environment}${src.site ? ` · ${src.site}` : ''}`),
      );
      head.append(titleWrap, pill(hb.label, hb.tone));

      const meta = el('div', 'amis-source-meta');
      meta.append(pill(src.type, 'accent'));
      if (!src.enabled) meta.append(pill('Désactivée', 'warn'));
      if (h?.lastLatencyMs != null) meta.append(el('span', null, `Latence : ${h.lastLatencyMs} ms`));
      if (h?.lastWatchdogAt) meta.append(el('span', null, `Watchdog : ${ago(h.lastWatchdogAt)}`));
      if (src.linkedPrometheusSourceId) meta.append(pill('Liée à Prometheus', 'ok'));
      for (const matcher of src.enforcedLabelMatchers || []) {
        meta.append(pill(`Forcé : ${matcher}`, 'pending'));
      }

      const actions = el('div', 'amis-source-actions');
      actions.append(roleGuardedButton('Tester', 'ghost compact', canOperate, 'MONITORING_OPERATOR', async (ev) => {
        await busy(ev.currentTarget, 'Test…', async () => {
          const res = await featureApi('amis', `/api/v1/monitoring/sources/${encodeURIComponent(src.id)}/test`, { method: 'POST' });
          toast(res.reachable
            ? `Source ${src.sourceKey} joignable (${res.latencyMs} ms${res.version ? `, v${res.version}` : ''}).`
            : `Source ${src.sourceKey} injoignable : ${res.detail || res.errorCategory}`, res.reachable ? 'ok' : 'error');
          await loadSourcesTab(viewSignal());
        });
      }));

      if (src.type === 'PROMETHEUS') {
        actions.append(roleGuardedButton('Réconcilier', 'ghost compact', canOperate, 'MONITORING_OPERATOR', async (ev) => {
          await busy(ev.currentTarget, 'Réconciliation…', async () => {
            const sum = await featureApi('amis', `/api/v1/monitoring/sources/${encodeURIComponent(src.id)}/reconcile`, { method: 'POST' });
            toast(`Réconciliation ${src.sourceKey} : ${sum.confirmedPushPull} confirmée(s), ${sum.pullOnlyCreated} pull-only, ${sum.mismatchesDetected} écart(s).`);
            await renderHealthStrip(viewSignal());
          });
        }));
        actions.append(roleGuardedButton('PromQL', 'ghost compact', canOperate, 'MONITORING_OPERATOR', () => {
          const select = $('#amis-promql-source');
          if (select) {
            select.value = src.id;
            syncEnforcedMatchersHint();
            $('#amis-promql-input')?.focus();
          }
        }));
      } else {
        actions.append(roleGuardedButton('Rotation secret', 'ghost compact', canAdmin, 'MONITORING_ADMIN', async () => {
          const confirmed = await confirmAction({
            title: `Démarrer la rotation de secret pour ${src.sourceKey}`,
            accept: 'Générer une clé secondaire',
            lines: [
              ['Principe', 'Double clé sans coupure : l’ancienne clé reste acceptée pendant la fenêtre de rotation.'],
              ['Clôture', 'Une fois le client reconfiguré, confirmez la clôture pour révoquer l’ancienne clé.'],
            ],
          });
          if (!confirmed) return;
          try {
            const res = await featureApi('amis', `/api/v1/monitoring/sources/${encodeURIComponent(src.id)}/rotate-secret`, {
              method: 'POST',
              body: { action: 'start', reason: 'Rotation depuis Control Center' },
            });
            openSecretResultDrawer(src, res.issuedSecret);
          } catch (error) { report(error); }
        }));
      }

      card.append(head, meta, actions);
      grid.append(card);
    }
    host.replaceChildren(grid);
  } catch (error) {
    if (!isAbortError(error)) {
      host.replaceChildren(empty('Impossible de charger les sources AMIS.', error.message));
    }
  }
}

function openSecretResultDrawer(src, secretValue) {
  const box = el('div', 'stack');
  box.append(
    el('p', null, 'Nouveau secret secondaire émis (affiché une seule fois, jamais conservé en clair côté UI) :'),
    el('pre', 'amis-result-pre', secretValue || '—'),
    el('p', 'hint', `Endpoint webhook : /api/v1/ingestion/webhooks/${src.webhookEndpointId}`),
  );
  const completeBtn = el('button', 'primary', 'Clore la rotation (révoquer l’ancienne clé)');
  completeBtn.type = 'button';
  completeBtn.addEventListener('click', async () => {
    await busy(completeBtn, 'Clôture…', async () => {
      await featureApi('amis', `/api/v1/monitoring/sources/${encodeURIComponent(src.id)}/rotate-secret`, {
        method: 'POST',
        body: { action: 'complete', reason: 'Clôture depuis Control Center' },
      });
      toast(`Rotation clôturée pour ${src.sourceKey}.`);
    });
  });
  box.append(completeBtn);
  openDrawer(`Rotation de secret · ${src.sourceKey}`, box);
}

function syncPromqlSourceSelect(canOperate) {
  const select = $('#amis-promql-source');
  const runBtn = $('#amis-promql-run');
  if (!select) return;
  const promSources = cachedSources.filter((s) => s.type === 'PROMETHEUS');
  const prev = select.value;
  select.replaceChildren(...promSources.map((s) => {
    const opt = document.createElement('option');
    opt.value = s.id;
    opt.textContent = `${s.name} (${s.sourceKey})`;
    return opt;
  }));
  if (prev && promSources.some((s) => s.id === prev)) select.value = prev;
  if (runBtn) {
    runBtn.disabled = !canOperate || promSources.length === 0;
    runBtn.title = !canOperate ? 'Rôle MONITORING_OPERATOR requis'
      : (promSources.length === 0 ? 'Ajoutez une source PROMETHEUS pour exécuter un diagnostic' : 'Exécuter via PromqlGuard');
  }
  syncEnforcedMatchersHint();
}

function syncEnforcedMatchersHint() {
  const host = $('#amis-promql-enforced');
  const select = $('#amis-promql-source');
  if (!host || !select) return;
  const src = cachedSources.find((s) => s.id === select.value);
  const matchers = src?.enforcedLabelMatchers || [];
  if (!matchers.length) {
    host.replaceChildren(el('span', 'hint', 'Aucun label forcé configuré sur cette source (garde AST PromqlGuard active).'));
    return;
  }
  host.replaceChildren(
    el('span', 'hint', 'Labels injectés automatiquement par PromqlGuard : '),
    ...matchers.map((m) => pill(m, 'pending')),
  );
}

async function runPromqlDiagnostic() {
  const sourceId = $('#amis-promql-source')?.value;
  const promql = $('#amis-promql-input')?.value?.trim();
  const out = $('#amis-promql-output');
  if (!sourceId || !promql || !out) return;
  out.replaceChildren(skeleton('list', 'Exécution PromQL sécurisée…'));
  try {
    const res = await featureApi('amis', `/api/v1/monitoring/sources/${encodeURIComponent(sourceId)}/query`, {
      method: 'POST',
      body: { promql, timeoutSeconds: 10, maxSeries: 50 },
    });
    const summary = summarizePromqlResult(res);
    const nodes = [];
    if (summary.truncated) {
      nodes.push(pill('Résultat tronqué (maxSeries ou plafond 4 MiB atteint)', 'warn'));
    }
    if (summary.emptyOrNanCount > 0) {
      nodes.push(pill(`${summary.emptyOrNanCount} valeur(s) NaN/vide (jamais assimilées à 0)`, 'warn'));
    }
    for (const w of summary.warnings) nodes.push(pill(`Avertissement : ${w}`, 'warn'));
    nodes.push(el('pre', 'amis-result-pre', summary.lines.join('\n')));
    out.replaceChildren(...nodes);
  } catch (error) {
    out.replaceChildren(pill(`Requête refusée ou indisponible : ${error.message}`, 'danger'));
  }
}

/* ── Onglet 2 : Alertes actives & Réconciliation ─────────────────────── */

async function loadAlertsTab(signal) {
  const host = $('#amis-alerts-host');
  if (!host) return;
  host.replaceChildren(skeleton('table', 'Chargement des alertes canoniques…'));
  const statusVal = $('#amis-filter-status')?.value || '';
  const sevVal = $('#amis-filter-severity')?.value || '';
  const srcVal = $('#amis-filter-source')?.value?.trim() || '';

  const q = new URLSearchParams({ limit: '100' });
  if (statusVal) q.set('status', statusVal);
  if (sevVal) q.set('severity', sevVal);
  if (srcVal) q.set('sourceKey', srcVal);

  try {
    const alerts = await featureApi('amis', `/api/v1/monitoring/alerts?${q.toString()}`, { signal });
    if (!alerts?.length) {
      host.replaceChildren(empty('Aucune alerte AMIS pour ces critères.', 'Ajustez les filtres ou attendez une notification webhook / collecte Pull.'));
      return;
    }
    const rows = alerts.map((a) => {
      const tr = document.createElement('tr');
      const nameTh = el('th', null, a.alertName);
      const statusPill = pill(a.status, a.status === 'FIRING' ? 'danger' : (a.status === 'RESOLVED' ? 'ok' : 'warn'));
      const sevPill = pill(a.severityNormalized || 'UNKNOWN', SEVERITY_TONES[a.severityNormalized] || 'neutral');
      const rec = badgeForReconciliation(a.reconciliation);
      const supp = badgeForSuppression(a.suppression);
      const recWrap = el('div', 'amis-source-meta');
      recWrap.append(pill(rec.label, rec.tone));
      if (a.suppression && a.suppression !== 'NONE') recWrap.append(pill(supp.label, supp.tone));
      const historyBtn = el('button', 'ghost compact', `Frise (#${a.instanceSeq})`);
      historyBtn.type = 'button';
      historyBtn.addEventListener('click', () => openAlertHistoryDrawer(a));

      tr.append(
        nameTh,
        td('Statut', statusPill),
        td('Sévérité', sevPill),
        td('Réconciliation', recWrap),
        td('Source', a.sourceKey),
        td('Observée', a.lastObservedAt ? `${ago(a.lastObservedAt)} (${stamp(a.lastObservedAt)})` : '—'),
        td('Historique', historyBtn),
      );
      return tr;
    });
    host.replaceChildren(makeTable(
      'Alertes canoniques AMIS et état de réconciliation Push/Pull',
      ['Alerte', 'Statut', 'Sévérité', 'Réconciliation & Suppression', 'Source', 'Dernière observation', 'Historique'],
      rows,
    ));
  } catch (error) {
    if (!isAbortError(error)) host.replaceChildren(empty('Impossible de charger les alertes AMIS.', error.message));
  }
}

async function openAlertHistoryDrawer(alert) {
  const box = el('div', 'stack');
  box.append(el('p', 'hint', `Clé canonique : ${alert.canonicalKey} · Cycle : ${alert.cycleId}`));
  box.append(skeleton('list', 'Lecture de la frise instanceSeq…'));
  openDrawer(`Historique · ${alert.alertName}`, box);
  try {
    const history = await featureApi('amis', `/api/v1/monitoring/alerts/${encodeURIComponent(alert.id)}/history`);
    const list = el('ul', 'stack');
    for (const t of history || []) {
      const li = el('li', null, `#${t.instanceSeq} · ${t.previousStatus || 'INIT'} → ${t.nextStatus} · ${t.reason || ''} (${stamp(t.transitionedAt)})`);
      list.append(li);
    }
    box.replaceChildren(el('p', 'hint', `Clé canonique : ${alert.canonicalKey} · Cycle : ${alert.cycleId}`),
      history?.length ? list : empty('Aucune transition enregistrée.'));
  } catch (error) {
    box.replaceChildren(empty('Historique indisponible.', error.message));
  }
}

/* ── Onglet 3 : Quarantaine, Formats inconnus & Replay 2 étapes ──────── */

async function loadQuarantineTab(signal) {
  const unknownHost = $('#amis-unknown-host');
  const qHost = $('#amis-quarantine-host');
  if (!unknownHost || !qHost) return;
  unknownHost.replaceChildren(skeleton('list', 'Chargement des formats inconnus…'));
  qHost.replaceChildren(skeleton('table', 'Chargement de la quarantaine…'));
  const canOperate = await hasRole('MONITORING_OPERATOR', 'MONITORING_ADMIN');
  const dryBtn = $('#amis-replay-dryrun');
  if (dryBtn) {
    dryBtn.disabled = !canOperate;
    dryBtn.title = canOperate ? 'Simuler le replay sans modifier les alertes' : 'Rôle MONITORING_OPERATOR requis';
  }

  try {
    const [unknowns, items, isParserAdmin] = await Promise.all([
      featureApi('amis', '/api/v1/monitoring/formats/unknown', { signal }),
      featureApi('amis', '/api/v1/monitoring/quarantine?status=OPEN&limit=50', { signal }),
      hasRole('PARSER_ADMIN'),
    ]);

    if (!unknowns?.length) {
      unknownHost.replaceChildren(empty('Aucun format JSON inconnu en attente.', 'Tous les webhooks reçus ont été reconnus par un parseur actif.'));
    } else {
      const rows = unknowns.map((u) => {
        const tr = document.createElement('tr');
        const actions = el('div', 'amis-source-actions');
        const proposeBtn = roleGuardedButton('Proposer mapping (brouillon)', 'primary compact', isParserAdmin, 'PARSER_ADMIN', async () => {
          await busy(proposeBtn, 'Analyse…', async () => {
            const res = await featureApi(
              'amis',
              `/api/v1/monitoring/formats/unknown/${encodeURIComponent(u.structureHash)}/propose-mapping`,
              { method: 'POST', body: {} },
            );
            toast(`Brouillon ${res.draft.parserId}@${res.draft.parserVersion} créé (DRAFT).`);
            const hashInput = $('#amis-replay-hash');
            const pidInput = $('#amis-replay-parser-id');
            const pverInput = $('#amis-replay-parser-version');
            if (hashInput) hashInput.value = u.structureHash;
            if (pidInput) pidInput.value = res.draft.parserId;
            if (pverInput) pverInput.value = res.draft.parserVersion;
            openProposedMappingDrawer(res);
          });
        });
        const prefillBtn = el('button', 'ghost compact', 'Cibler en Replay');
        prefillBtn.type = 'button';
        prefillBtn.addEventListener('click', () => {
          const hashInput = $('#amis-replay-hash');
          if (hashInput) { hashInput.value = u.structureHash; hashInput.focus(); }
        });
        actions.append(proposeBtn, prefillBtn);
        tr.append(
          el('th', null, u.structureHash.slice(0, 16) + '…'),
          td('Volume', String(u.count)),
          td('Sources', (u.sourceKeys || []).join(', ')),
          td('Dernière vue', u.lastSeenAt ? ago(u.lastSeenAt) : '—'),
          td('Action', actions),
        );
        return tr;
      });
      unknownHost.replaceChildren(makeTable('Formats JSON inconnus regroupés par structure_hash',
        ['Empreinte structurelle', 'Occurrences', 'Sources', 'Dernière observation', 'Action'], rows));
    }

    if (!items?.length) {
      qHost.replaceChildren(empty('La quarantaine est vide.', 'Aucune notification en erreur ou partiellement extraite.'));
    } else {
      const rows = items.map((q) => {
        const tr = document.createElement('tr');
        const dismissBtn = roleGuardedButton('Clore', 'ghost compact', canOperate, 'MONITORING_OPERATOR', async () => {
          const ok = await confirmAction({
            title: `Clore l’élément de quarantaine (${q.reason})`,
            accept: 'Clore avec audit',
            lines: [
              ['Source', q.sourceKey],
              ['Motif', 'Action tracée dans le journal d’audit chaîné AMIS.'],
            ],
          });
          if (!ok) return;
          try {
            await featureApi('amis', `/api/v1/monitoring/quarantine/${encodeURIComponent(q.id)}/dismiss`, {
              method: 'POST',
              body: { reason: 'Clos depuis Control Center' },
            });
            toast('Élément de quarantaine clos.');
            await loadQuarantineTab(viewSignal());
            await renderHealthStrip(viewSignal());
          } catch (error) { report(error); }
        });
        tr.append(
          el('th', null, q.reason),
          td('Source', q.sourceKey),
          td('Empreinte', q.structureHash ? `${q.structureHash.slice(0, 12)}…` : '—'),
          td('Détail', q.errorMessage || '—'),
          td('Reçu', q.createdAt ? ago(q.createdAt) : '—'),
          td('Action', dismissBtn),
        );
        return tr;
      });
      qHost.replaceChildren(makeTable('Éléments ouverts en quarantaine',
        ['Motif', 'Source', 'Structure', 'Message', 'Date', 'Action'], rows));
    }
  } catch (error) {
    if (!isAbortError(error)) {
      qHost.replaceChildren(empty('Impossible de lire la quarantaine.', error.message));
    }
  }
}

function openProposedMappingDrawer(result) {
  const draft = result.draft || {};
  const box = el('div', 'stack');
  const meta = el('div', 'amis-source-meta');
  meta.append(
    pill(`État : ${draft.status || 'DRAFT'}`, 'warn'),
    pill(`Alertes extraites (test) : ${result.sampleExtractedCount ?? 0}`, result.sampleExtractedCount > 0 ? 'ok' : 'warn'),
    pill(`${result.provider || 'proposer'} · ${result.model || ''}`, 'accent'),
  );
  const notesList = el('ul', 'stack');
  for (const note of result.notes || []) {
    notesList.append(el('li', null, note));
  }
  const dslPreview = el('pre', 'amis-payload-pre', JSON.stringify({
    parserId: draft.parserId,
    parserVersion: draft.parserVersion,
    status: draft.status,
    structureHashFilter: draft.structureHashFilter,
    itemsPointer: draft.itemsPointer,
    requiredPointers: draft.requiredPointers,
    nameMapping: draft.nameMapping,
    statusMapping: draft.statusMapping,
    severityMapping: draft.severityMapping,
    startsAtMapping: draft.startsAtMapping,
    labelPointers: draft.labelPointers,
  }, null, 2));
  const samplePreview = el('pre', 'amis-payload-pre', result.anonymizedSample || '');
  box.append(
    meta,
    notesList,
    el('h4', null, 'Définition DSL proposée (DRAFT uniquement — 4 yeux requis)'),
    dslPreview,
    el('h4', null, 'Échantillon structurel anonymisé (non fiable)'),
    samplePreview,
  );
  openDrawer(`Brouillon proposé · ${draft.parserId || ''}@${draft.parserVersion || ''}`, box);
}

async function runReplayStep(mode) {
  const parserId = $('#amis-replay-parser-id')?.value?.trim();
  const parserVersion = $('#amis-replay-parser-version')?.value?.trim();
  const structureHash = $('#amis-replay-hash')?.value?.trim() || null;
  const reason = $('#amis-replay-reason')?.value?.trim();
  const maxItems = Number($('#amis-replay-max')?.value || 500);
  const out = $('#amis-replay-status');
  const applyBtn = $('#amis-replay-apply');
  if (!parserId || !parserVersion || !reason) {
    toast('Renseignez parserId, parserVersion et un motif obligatoire.', 'error');
    return;
  }
  const payload = { mode, parserId, parserVersion, structureHash, maxItems, reason };
  try {
    const job = await featureApi('amis', '/api/v1/monitoring/replay-jobs', { method: 'POST', body: payload });
    if (mode === 'DRY_RUN') {
      lastDryRunPayload = payload;
      if (applyBtn) applyBtn.disabled = false;
    } else {
      lastDryRunPayload = null;
      if (applyBtn) applyBtn.disabled = true;
    }
    if (out) {
      out.replaceChildren(
        pill(`Job ${job.mode} · ${job.status}`, job.status === 'COMPLETED' ? 'ok' : 'warn'),
        el('span', 'hint', `Traités : ${job.processed} · Réussis : ${job.succeeded} · Ignorés (anti-désordre) : ${job.skipped} · Échecs : ${job.failed}`),
      );
    }
    toast(`Replay ${job.mode} terminé (${job.succeeded} réussi(s), ${job.skipped} ignoré(s)).`);
    if (mode === 'APPLY') {
      await loadQuarantineTab(viewSignal());
      await renderHealthStrip(viewSignal());
    }
  } catch (error) {
    report(error);
  }
}

/* ── Onglet 4 : Atelier Parseurs DSL & Shadow ────────────────────────── */

async function loadParsersTab(signal) {
  const host = $('#amis-parsers-host');
  if (!host) return;
  host.replaceChildren(skeleton('list', 'Chargement des parseurs…'));
  const [identity, isParserAdmin, canOperate] = await Promise.all([
    currentIdentity(),
    hasRole('PARSER_ADMIN'),
    hasRole('MONITORING_OPERATOR', 'MONITORING_ADMIN'),
  ]);
  const testBtn = $('#amis-parser-test-run');
  if (testBtn) {
    testBtn.disabled = !canOperate;
    testBtn.title = canOperate ? 'Tester la détection et le parsing sur ce JSON' : 'Rôle MONITORING_OPERATOR requis';
  }

  try {
    const parsers = await featureApi('amis', '/api/v1/monitoring/parsers', { signal });
    if (!parsers?.length) {
      host.replaceChildren(empty('Aucun parseur enregistré.'));
      return;
    }

    const cards = el('div', 'amis-cards-grid');
    for (const p of parsers) {
      const card = el('article', 'amis-source-card');
      const head = el('div', 'amis-source-head');
      head.append(
        el('h3', 'amis-source-title', `${p.parserId}@${p.parserVersion}`),
        pill(`Prio ${p.priority}`, 'accent'),
      );
      card.append(head, el('p', 'hint', `Format : ${p.formatType}`));

      if (p.formatType === 'CUSTOM_DECLARED_FORMAT') {
        try {
          const versions = await featureApi('amis', `/api/v1/monitoring/parsers/${encodeURIComponent(p.parserId)}`, { signal });
          const def = Array.isArray(versions) ? versions.find((v) => v.parserVersion === p.parserVersion) : versions;
          if (def) {
            const stepper = el('div', 'amis-stepper');
            for (const st of DSL_STEPS) {
              const sNode = el('span', 'amis-step', st);
              const stepSt = dslStepState(def.status, st);
              if (stepSt === 'current') sNode.dataset.current = 'true';
              if (stepSt === 'done') sNode.dataset.done = 'true';
              stepper.append(sNode);
            }
            card.append(stepper, el('span', 'hint', `Auteur : ${def.createdBy}${def.promotedBy ? ` · Promu par : ${def.promotedBy}` : ''}`));

            const actions = el('div', 'amis-source-actions');
            const shadowBtn = el('button', 'ghost compact', 'Rapport Shadow');
            shadowBtn.type = 'button';
            shadowBtn.addEventListener('click', () => openShadowReportDrawer(def));
            actions.append(shadowBtn);

            if (def.status === 'SHADOW') {
              const check = evaluateFourEyesPromotion(def, identity?.name, isParserAdmin);
              const promoteBtn = el('button', 'primary compact', 'Promouvoir ACTIVE');
              promoteBtn.type = 'button';
              promoteBtn.disabled = !check.allowed;
              promoteBtn.title = check.reason;
              if (check.allowed) {
                promoteBtn.addEventListener('click', async () => {
                  await busy(promoteBtn, 'Promotion…', async () => {
                    await featureApi('amis', `/api/v1/monitoring/parsers/${encodeURIComponent(def.id)}/transition`, {
                      method: 'POST',
                      body: { targetState: 'ACTIVE', reason: 'Promotion 4 yeux validée' },
                    });
                    toast(`Parseur ${def.parserId}@${def.parserVersion} activé.`);
                    await loadParsersTab(viewSignal());
                  });
                });
              }
              actions.append(promoteBtn);
            }
            card.append(actions);
          }
        } catch {
          /* détail non critique */
        }
      }
      cards.append(card);
    }
    host.replaceChildren(cards);
  } catch (error) {
    if (!isAbortError(error)) host.replaceChildren(empty('Impossible de charger les parseurs.', error.message));
  }
}

async function openShadowReportDrawer(def) {
  const box = el('div', 'stack');
  box.append(skeleton('list', 'Lecture du rapport Shadow…'));
  openDrawer(`Rapport Shadow · ${def.parserId}@${def.parserVersion}`, box);
  try {
    const rep = await featureApi('amis', `/api/v1/monitoring/parsers/${encodeURIComponent(def.id)}/shadow-report?limit=30`);
    const rate = rep.totalObserved > 0 ? Math.round((rep.matchedCount * 100) / rep.totalObserved) : 100;
    const summary = el('div', 'amis-source-meta');
    summary.append(
      pill(`Observés : ${rep.totalObserved}`, 'accent'),
      pill(`Concordance : ${rate} %`, rep.divergenceCount === 0 ? 'ok' : 'warn'),
      pill(`Écarts : ${rep.divergenceCount}`, rep.divergenceCount === 0 ? 'ok' : 'danger'),
    );
    const items = (rep.recentResults || []).map((r) => el('li', null,
      `${r.matched ? '✓' : '⚠'} ${stamp(r.observedAt)} · actif=${r.activeCount} vs shadow=${r.shadowCount}${r.divergenceSummary ? ` (${r.divergenceSummary})` : ''}`));
    box.replaceChildren(summary, items.length ? el('ul', 'stack') : empty('Aucun trafic observé en Shadow pour l’instant.'));
    if (items.length) box.querySelector('ul').append(...items);
  } catch (error) {
    box.replaceChildren(empty('Rapport Shadow indisponible.', error.message));
  }
}

async function runParserTestBench() {
  const raw = $('#amis-parser-test-input')?.value?.trim();
  const out = $('#amis-parser-test-output');
  if (!raw || !out) return;
  let parsedJson;
  try {
    parsedJson = JSON.parse(raw);
  } catch {
    out.replaceChildren(pill('JSON invalide : corrigez la syntaxe avant de tester.', 'danger'));
    return;
  }
  out.replaceChildren(skeleton('list', 'Test de détection et d’extraction…'));
  try {
    const res = await featureApi('amis', '/api/v1/monitoring/parsers/test', {
      method: 'POST',
      body: { payload: parsedJson },
    });
    out.replaceChildren(
      pill(`Format : ${res.detection?.format || 'UNKNOWN'}`, res.selectedParserId ? 'ok' : 'warn'),
      pill(`Parseur : ${res.selectedParserId || 'aucun'}`, 'accent'),
      el('pre', 'amis-result-pre', JSON.stringify(res.parseResult || res.detection, null, 2)),
    );
  } catch (error) {
    out.replaceChildren(pill(`Erreur : ${error.message}`, 'danger'));
  }
}

/* ── Navigation par onglets (Modern Web Guidance accessible tabs) ────── */

function selectTab(nextTab, { syncUrl = true } = {}) {
  activeTab = TABS.includes(nextTab) ? nextTab : 'sources';
  const tabs = [...document.querySelectorAll('#amis-tablist button[role="tab"]')];
  for (const tab of tabs) {
    const selected = tab.dataset.tab === activeTab;
    tab.setAttribute('aria-selected', String(selected));
    tab.tabIndex = selected ? 0 : -1;
    if (selected) tab.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }
  for (const key of TABS) {
    const panel = $(`#amis-panel-${key}`);
    if (!panel) continue;
    if (key === activeTab) panel.removeAttribute('hidden');
    else panel.setAttribute('hidden', 'until-found');
  }
  if (syncUrl) {
    setParams({ onglet: activeTab === 'sources' ? null : activeTab });
  }
  return loadActiveTab(viewSignal());
}

async function loadActiveTab(signal) {
  if (activeTab === 'sources') return loadSourcesTab(signal);
  if (activeTab === 'alerts') return loadAlertsTab(signal);
  if (activeTab === 'quarantine') return loadQuarantineTab(signal);
  return loadParsersTab(signal);
}

/* ── Câblage unique & point d'entrée ─────────────────────────────────── */

function wireOnce() {
  if (wired) return;
  wired = true;

  const tablist = $('#amis-tablist');
  if (tablist) {
    tablist.addEventListener('click', (ev) => {
      const btn = ev.target.closest('button[role="tab"]');
      if (btn) selectTab(btn.dataset.tab);
    });
    tablist.addEventListener('keydown', (ev) => {
      const tabs = [...tablist.querySelectorAll('button[role="tab"]')];
      const idx = tabs.indexOf(document.activeElement);
      if (idx < 0) return;
      let next = -1;
      if (ev.key === 'ArrowRight') next = (idx + 1) % tabs.length;
      else if (ev.key === 'ArrowLeft') next = (idx - 1 + tabs.length) % tabs.length;
      else if (ev.key === 'Home') next = 0;
      else if (ev.key === 'End') next = tabs.length - 1;
      if (next >= 0) {
        ev.preventDefault();
        tabs[next].focus();
      }
    });
  }

  for (const key of TABS) {
    $(`#amis-panel-${key}`)?.addEventListener('beforematch', () => selectTab(key));
  }

  $('#amis-refresh')?.addEventListener('click', () => view());
  $('#amis-open-create-source')?.addEventListener('click', () => $('#amis-source-dialog')?.showModal());
  $('#amis-cancel-source')?.addEventListener('click', () => $('#amis-source-dialog')?.close());
  $('#amis-source-form')?.addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const cmd = {
      sourceKey: $('#amis-src-key').value.trim(),
      name: $('#amis-src-name').value.trim(),
      type: $('#amis-src-type').value,
      baseUrl: $('#amis-src-url').value.trim() || null,
      environment: $('#amis-src-env').value.trim() || 'PRODUCTION',
    };
    try {
      const created = await featureApi('amis', '/api/v1/monitoring/sources', { method: 'POST', body: cmd });
      $('#amis-source-dialog').close();
      ev.target.reset();
      toast(`Source ${created.source.sourceKey} créée.`);
      if (created.issuedWebhookSecret) {
        openSecretResultDrawer(created.source, created.issuedWebhookSecret);
      }
      await view();
    } catch (error) { report(error); }
  });

  // Console PromQL presets
  const presetsHost = $('#amis-promql-presets');
  if (presetsHost) {
    presetsHost.replaceChildren(...PROMQL_PRESETS.map((preset) => {
      const b = el('button', 'ghost compact', preset.label);
      b.type = 'button';
      b.title = preset.hint;
      b.addEventListener('click', () => {
        const input = $('#amis-promql-input');
        if (input) { input.value = preset.promql; input.focus(); }
      });
      return b;
    }));
  }
  $('#amis-promql-source')?.addEventListener('change', syncEnforcedMatchersHint);
  $('#amis-promql-run')?.addEventListener('click', runPromqlDiagnostic);

  // Filtres alertes synchronisés avec le hash (#/monitoring?onglet=alerts&status=FIRING)
  for (const id of ['#amis-filter-status', '#amis-filter-severity', '#amis-filter-source']) {
    $(id)?.addEventListener('change', () => {
      setParams({
        onglet: 'alerts',
        status: $('#amis-filter-status').value || null,
        severity: $('#amis-filter-severity').value || null,
        sourceKey: $('#amis-filter-source').value.trim() || null,
      });
      loadAlertsTab(viewSignal());
    });
  }

  // Replay 2 étapes
  $('#amis-replay-dryrun')?.addEventListener('click', () => runReplayStep('DRY_RUN'));
  $('#amis-replay-apply')?.addEventListener('click', async () => {
    if (!lastDryRunPayload) {
      toast('Exécutez d’abord une simulation DRY_RUN avant APPLY.', 'error');
      return;
    }
    const ok = await confirmAction({
      title: 'Confirmer le replay APPLY',
      accept: 'Exécuter APPLY',
      lines: [
        ['Parseur', `${lastDryRunPayload.parserId}@${lastDryRunPayload.parserVersion}`],
        ['Sécurité', 'Les événements auront l’origine REPLAY et la garde anti-désordre protège les alertes résolues.'],
      ],
    });
    if (ok) await runReplayStep('APPLY');
  });

  $('#amis-parser-test-run')?.addEventListener('click', runParserTestBench);
}

export async function view() {
  wireOnce();
  const content = $('#amis-content');
  const disabledHost = $('#amis-disabled');
  if (!(await featureEnabled('amis'))) {
    if (content) content.hidden = true;
    if (disabledHost) {
      disabledHost.hidden = false;
      disabledHost.replaceChildren(unavailableFeature(
        'Le module Supervision AMIS n’est pas activé sur cette instance.',
        'Activez-le pour superviser plusieurs instances Prometheus, recevoir les webhooks Alertmanager et gérer la quarantaine.',
        'Propriété serveur : kex.agent.amis.enabled=true',
      ));
    }
    return;
  }
  if (disabledHost) disabledHost.hidden = true;
  if (content) content.hidden = false;

  const q = params();
  const urlTab = q.get('onglet');
  if ($('#amis-filter-status')) $('#amis-filter-status').value = q.get('status') || '';
  if ($('#amis-filter-severity')) $('#amis-filter-severity').value = q.get('severity') || '';
  if ($('#amis-filter-source')) $('#amis-filter-source').value = q.get('sourceKey') || '';

  const signal = viewSignal();
  await Promise.all([
    renderHealthStrip(signal),
    selectTab(urlTab || activeTab, { syncUrl: false }),
  ]);
}
