// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Captures de référence des vues graphiques : carte des flux (pleine et compacte), rattrapage
// projeté d'un groupe, déroulé d'une investigation, chronologie corrélée d'un incident.
//
// Une comparaison de pixels sur la console entière dériverait au premier lissage de police (voir
// surfaces.mjs). Ici, seule la géométrie est capturée : chaque vue est un SVG dont les positions
// sont calculées à partir des données, jamais mesurées sur le texte, et le texte est masqué avant
// la capture. Les données sont simulées et l'horloge figée, donc deux exécutions ne diffèrent que si
// le dessin a changé. La comparaison est faite par scripts/compare-screenshots.py --all.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 KEX_VISUAL_DIR=/tmp/visual \
//     node src/test/browser/visual-references.mjs
//   python3 scripts/compare-screenshots.py --all /tmp/visual src/test/browser/references
//
// Un changement de dessin voulu : relancer avec KEX_VISUAL_DIR=src/test/browser/references, ou
// reprendre les captures de l'artefact `visual-references` de la CI, qui font foi.
import assert from 'node:assert/strict';
import { mkdir } from 'node:fs/promises';

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const BASE = process.env.KEX_AGENT_URL ?? 'http://localhost:8081';
const TOKEN = process.env.KEX_AGENT_API_KEY ?? 'ci-secret';
const OUT = process.env.KEX_VISUAL_DIR ?? 'target/visual';
await mkdir(OUT, { recursive: true });

const NOW = Date.parse('2026-12-04T10:00:00Z');
const at = (minutes) => new Date(NOW + minutes * 60_000).toISOString();
const measured = (value) => ({ value, measured: true });
const reading = (tool, data) => ({ tool, data, coverage: { complete: true, stopReason: 'EXHAUSTED' }, warnings: [],
  truncated: false, unavailable: null });

const topics = { topics: ['orders', 'orders.validated', 'payments', 'orders.dlt'].map((name) => ({ name, partitions: 6,
  records: measured(1200), lastActivityMs: measured(NOW), deadLetter: name.endsWith('.dlt') })),
coverage: { complete: true, stopReason: 'EXHAUSTED', notReached: [] }, warnings: [], truncated: false, unavailable: null };
const lagFor = (topic) => ({ topic, groupsExamined: 2, groupsInCluster: 2, coverage: { complete: true }, warnings: [], truncated: false,
  groups: topic === 'orders' ? [
    { groupId: 'order-processor-group', state: 'STABLE', type: 'CONSUMER', recordLag: measured(5400), lagMillis: measured(90_000),
      partitionsWithoutCommit: 0, verdict: 'LAGGING' },
    { groupId: 'adhoc-reader', state: 'EMPTY', type: 'CLASSIC', recordLag: { measured: false, reason: 'aucun commit' },
      lagMillis: { measured: false }, partitionsWithoutCommit: 6, verdict: 'NOT_MEASURED' }]
    : topic === 'orders.validated' ? [
      { groupId: 'billing-group', state: 'STABLE', type: 'CONSUMER', recordLag: measured(2), lagMillis: measured(400),
        partitionsWithoutCommit: 0, verdict: 'CAUGHT_UP' }]
      : [] });
const topology = { origin: 'declared', topics: ['orders', 'orders.validated', 'payments'], services: [
  { service: 'checkout', produces: ['orders', 'payments'], consumes: [], consumer_groups: [], depends_on: [], origin: 'declared' },
  { service: 'order-processor', produces: ['orders.validated'], consumes: ['orders'], consumer_groups: ['order-processor-group'],
    depends_on: ['pg-orders'], origin: 'declared' },
  { service: 'billing', produces: [], consumes: ['orders.validated'], consumer_groups: ['billing-group'], depends_on: ['stripe'],
    origin: 'declared' }] };

const evidence = (id, tool) => ({ evidence_id: id, tool, observation: 'observé' });
const investigation = {
  id: 'INV-20261204-100000-visual', tenant: 't', state: 'INVESTIGATING', budget: { max_tool_calls: 12, max_tokens: 200000 },
  alert: { alert_name: 'ConsumerLag', source: 'alertmanager' }, created_at: at(0), updated_at: at(14), tool_calls: 3,
  tokens: 600, diagnosis: null,
  signals: [{ alert_name: 'PgPoolExhausted', source: 'prometheus', received_at: at(6), reason: 'voisin direct' }],
  hypotheses: [
    { hypothesis_id: 'HYP-DB', statement: 'Verrou sur orders_audit_log', status: 'SUPPORTED', confidence_score: 0.8499,
      supporting_evidence: [evidence('EV-001', 'db.get_active_locks')], refuting_evidence: [evidence('EV-003', 'kex_recent_changes')],
      missing_checks: [] },
    { hypothesis_id: 'HYP-DEPLOY', statement: 'Déploiement v2.14.3', status: 'REFUTED', confidence_score: 0.2,
      supporting_evidence: [], refuting_evidence: [evidence('EV-002', 'deploy.history')], missing_checks: [] },
  ],
  observations: [
    { evidence_id: 'EV-001', tool: 'db.get_active_locks', source: 'pg', status: 'SUCCESS', executed_at: at(4), measured: true,
      documentary: false, stop_reason: 'EXHAUSTED' },
    { evidence_id: 'EV-002', tool: 'deploy.history', source: 'ci', status: 'SUCCESS', executed_at: at(8), measured: true,
      documentary: false, stop_reason: 'EXHAUSTED' },
    { evidence_id: 'EV-003', tool: 'kex_recent_changes', source: 'kex', status: 'PARTIAL', executed_at: at(11), measured: true,
      documentary: false, stop_reason: 'TIME_BUDGET' },
  ],
  events: [
    { from: null, to: 'INGESTED', at: at(0), reason: 'alerte' },
    { from: 'INGESTED', to: 'TRIAGED', at: at(1), reason: 'triée' },
    { from: 'TRIAGED', to: 'HYPOTHESIZING', at: at(2), reason: 'hypothèses' },
    { from: 'HYPOTHESIZING', to: 'INVESTIGATING', at: at(3), reason: 'collecte' },
  ],
};
const ledger = { confidence_threshold: 0.85, memory: [], hypotheses: [
  { hypothesis_id: 'HYP-DB', blockers: [], evidence: [
    { evidence_id: 'EV-001', tool: 'db.get_active_locks', role: 'supporting', counted: true, ignored_reason: null },
    { evidence_id: 'EV-003', tool: 'kex_recent_changes', role: 'refuting', counted: false, ignored_reason: 'relevé partiel' }] },
  { hypothesis_id: 'HYP-DEPLOY', blockers: [], evidence: [
    { evidence_id: 'EV-002', tool: 'deploy.history', role: 'refuting', counted: true, ignored_reason: null }] }] };
const summary = { id: investigation.id, state: investigation.state, alert_name: 'ConsumerLag', source: 'alertmanager',
  created_at: at(0), updated_at: at(14), tool_calls: 3, tokens: 600, budget: investigation.budget, hypotheses: 2, diagnosis: null };

const alert = (id, processId, processName, severity, first, last) => ({ id, processId, processName, severity,
  title: `Retard ${processName}`, analysis: 'analyse', recommendation: null, firstSeenAt: at(first), lastSeenAt: at(last),
  occurrences: 2, observations: [] });
const alerts = [alert('a-orders', 'order-integration', 'Order Integration', 'ERROR', -40, 0),
  alert('a-customers', 'customer-import', 'Customer Import', 'WARNING', -25, -5)];
const incidents = [{ cycleId: 'c42', detectedAt: at(0), processCount: 2, processNames: ['Order Integration', 'Customer Import'],
  severity: 'ERROR', titles: ['Retard'], alertIds: ['a-orders', 'a-customers'] }];
const lastCycle = { id: 'c42', startedAt: at(-2), finishedAt: at(0), events: [
  { at: at(-2), label: 'Cycle lancé', detail: '2 processus' }, { at: at(-1), label: 'Lecture Kafka', detail: 'orders' },
  { at: at(0), label: 'Cycle terminé', detail: '2 alertes' }] };
const changes = reading('kex_recent_changes', { changes: [
  { kind: 'CONFIG_CHANGED', topic: 'orders', observedAfter: at(-50), observedBy: at(-45), detail: 'retention.ms' },
  { kind: 'MEMBERS_LEFT', topic: 'orders', observedAfter: at(-35), observedBy: at(-30), detail: '1 membre' }] });

const browser = await chromium.launch();
const problems = [];
const shots = [];

async function open(view, { features = {} } = {}) {
  // La CSP de la console refuse, à raison, la feuille de style qui masque ici le texte. Elle n'est levée
  // que pour ces captures : les autres scripts la gardent, et c'est eux qui la mettent à l'épreuve.
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce',
    colorScheme: 'light', deviceScaleFactor: 1, bypassCSP: true });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await page.clock.setFixedTime(NOW);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/whoami', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, features: { ...body.features, topology: true, ...features } } });
  });
  await page.route('**/api/agent/kafka/topics', (route) => route.fulfill({ json: topics }));
  await page.route('**/api/agent/kafka/topics/*/lag', (route) =>
    route.fulfill({ json: lagFor(decodeURIComponent(route.request().url().split('/topics/')[1].split('/')[0])) }));
  await page.route('**/api/agent/kafka/cluster', (route) => route.fulfill({ json: reading('kex_cluster_health',
    { verdict: 'HEALTHY', brokersOnline: measured(3), brokersExpected: measured(3) }) }));
  await page.route('**/api/agent/kafka/topics/*/groups/*/catch-up', (route) => route.fulfill({ json: reading('kex_catch_up_estimate', {
    backlogRecords: measured(5400), productionRate: measured(12.5), consumptionRate: measured(16),
    estimatedCatchUpAt: measured(at(25)), verdict: 'CATCHING_UP', windowEnd: at(0) }) }));
  await page.route('**/api/agent/kafka/topics/*/groups/*/trend', (route) => route.fulfill({ json: reading('kex_consumer_lag_trend', {
    currentLag: measured(5400), previousLag: measured(6100), measuredAtMs: NOW, previousAtMs: measured(NOW - 600_000) }) }));
  await page.route('**/api/agent/kafka/changes?*', (route) => route.fulfill({ json: changes }));
  await page.route('**/api/agent/topology', (route) => route.fulfill({ json: topology }));
  await page.route('**/api/agent/investigations', (route) => route.fulfill({ json: [summary] }));
  await page.route('**/api/agent/investigations/*/ledger', (route) => route.fulfill({ json: ledger }));
  await page.route(`**/api/agent/investigations/${investigation.id}`, (route) => route.fulfill({ json: investigation }));
  await page.route('**/api/agent/supervision/overview', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, alerts, incidents, lastCycle, anomaliesDetected: alerts.length,
      agent: { ...body.agent, lastCycleAt: at(0), lastCycleId: 'c42' } } });
  });
  await page.route('**/api/agent/supervision/alerts', (route) => route.fulfill({ json: alerts }));
  await page.route('**/api/agent/decisions', (route) => route.fulfill({ json: [] }));
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  // Le texte est masqué, pas retiré : la géométrie ne dépend pas de lui, et la police du poste
  // ne doit pas décider d'une dérive.
  await page.addStyleTag({ content: 'svg text, svg tspan { visibility: hidden !important; }' });
  await page.mouse.move(0, 0);
  return { context, page };
}

async function capture(name, body) {
  try {
    const { context, page } = await body();
    shots.push(name);
    await context.close();
    return page;
  } catch (error) {
    problems.push(`  ✗ ${name}\n      ${error.message.split('\n')[0]}`);
    return null;
  }
}

async function shoot(locator, name) {
  await locator.waitFor();
  await locator.scrollIntoViewIfNeeded();
  const box = await locator.boundingBox();
  assert.ok(box && box.width > 100 && box.height > 40, `${name} : dessin vide ou écrasé`);
  await locator.screenshot({ path: `${OUT}/${name}`, animations: 'disabled', caret: 'hide' });
}

await capture('flow-map.png', async () => {
  const opened = await open('integrations');
  const map = opened.page.locator('#flow-map .flow-map-svg');
  await map.waitFor();
  await opened.page.locator('#flow-map .flow-node[data-id="group:billing-group"]').waitFor();
  await shoot(map, 'flow-map.png');
  return opened;
});

await capture('flow-map-selected.png', async () => {
  const opened = await open('integrations');
  const node = opened.page.locator('#flow-map .flow-node[data-id="topic:orders"]');
  await opened.page.locator('#flow-map .flow-node[data-id="group:billing-group"]').waitFor();
  await node.focus();
  await node.press(' ');
  await opened.page.locator('#flow-map .flow-map-svg.has-selection').waitFor();
  await shoot(opened.page.locator('#flow-map .flow-map-svg'), 'flow-map-selected.png');
  return opened;
});

await capture('flow-map-compact.png', async () => {
  const opened = await open('overview');
  const map = opened.page.locator('#overview-flow-map .flow-map-svg');
  await opened.page.locator('#overview-flow-map .flow-node[data-id="group:billing-group"]').waitFor();
  await shoot(map, 'flow-map-compact.png');
  return opened;
});

await capture('catch-up.png', async () => {
  const opened = await open('integrations');
  await opened.page.getByRole('button', { name: 'Flux du topic orders', exact: true }).click();
  const panel = opened.page.locator('#drawer-body details.catch-up').first();
  await panel.locator('summary').click();
  await shoot(panel.locator('.catch-up-chart'), 'catch-up.png');
  return opened;
});

await capture('investigation-timeline.png', async () => {
  const opened = await open('investigations', { features: { investigations: true } });
  await opened.page.getByRole('button', { name: `Ouvrir la fiche ${investigation.id}` }).click();
  await shoot(opened.page.locator('#investigation-detail .timeline-svg').first(), 'investigation-timeline.png');
  return opened;
});

await capture('incident-timeline.png', async () => {
  const opened = await open('incidents');
  const lanes = opened.page.locator('.incident-lanes');
  await lanes.waitFor();
  const select = lanes.locator('select');
  await select.focus();
  await select.locator('option[value="orders"]').waitFor({ state: 'attached' });
  await select.selectOption('orders');
  const read = opened.page.waitForResponse((response) => response.url().includes('/api/agent/kafka/changes'));
  await lanes.getByRole('button', { name: 'Lire les changements Kafka' }).click();
  await read;
  // Quatre couloirs : symptômes, cycle, décisions, et les changements Kafka lus à la demande.
  await lanes.locator('.timeline-svg .timeline-lane:nth-of-type(4), .timeline-svg rect.timeline-lane >> nth=3').first().waitFor();
  await shoot(lanes.locator('.timeline-svg').first(), 'incident-timeline.png');
  return opened;
});

await browser.close();
if (problems.length) {
  console.log(`${problems.length} capture(s) impossible(s) :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log(`${shots.length} captures de référence écrites dans ${OUT} : ${shots.join(', ')}`);
