// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Vues denses : le Centre d'opérations sur un écran, la frise d'Activité, les décisions en lignes et
// leur devenir. Tout est simulé : la CI ne lance pas de cycle et n'a ni cluster ni prévision.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/dense-views.mjs
import assert from 'node:assert/strict';
import { throttle } from './throttle.mjs';

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const BASE = process.env.KEX_AGENT_URL ?? 'http://localhost:8081';
const TOKEN = process.env.KEX_AGENT_API_KEY ?? 'ci-secret';
const DESKTOP = { width: 1440, height: 900 };

const problems = [];
const checks = [];
async function check(name, body) {
  try {
    await body();
    checks.push(`  ✓ ${name}`);
  } catch (error) {
    problems.push(`  ✗ ${name}\n      ${error.message.split('\n')[0]}`);
  }
}

const now = Date.now();
const at = (minutes) => new Date(now - minutes * 60_000).toISOString();
const STATES = ['ERROR', 'WARNING', 'OK', 'OK', 'WARNING', 'OK', 'UNKNOWN', 'OK'];
const processes = STATES.map((state, index) => ({ processId: `p${index}`, name: `Processus ${index}`, state, lastRun: at(2),
  durationMillis: 1000, delayMillis: state === 'UNKNOWN' ? null : 60_000, note: 'Relevé', coverage: { complete: true, stopReason: 'EXHAUSTED' } }));
const history = { cycles: Array.from({ length: 20 }, (_, i) => ({ id: `h${i}`, at: at(300 - i * 15), durationMillis: 50_000, measured: true,
  anomaliesDetected: i % 3, failure: null })),
processes: processes.map((item) => ({ processId: item.processId, points: Array.from({ length: 20 }, (_, i) => ({ cycleId: `h${i}`,
  at: at(300 - i * 15), state: item.state, delayMillis: 60_000 })) })) };
const alert = (id, processId, severity) => ({ id, processId, processName: processId, severity, title: `Alerte ${id}`, analysis: 'Constat',
  probableCause: null, confidence: 0.8, recommendation: null, capability: 'NOTIFY', pendingDecisionId: null, decisionIds: [],
  firstSeenAt: at(90), lastSeenAt: at(2), occurrences: 3, observations: [] });
const decision = (id, status, resolvedBy = null, minutes = 5) => ({ id, cycleId: 'c1', anomalyId: 'a1', processId: 'p0', processName: 'Processus 0',
  capability: 'RESTART_CONSUMER', objective: `Objectif ${id}`, context: 'Diagnostic réservé au panneau', action: `Action ${id}`, observations: [],
  estimatedImpact: 'Faible', confidence: 0.9, status, result: null, policyVersion: 'v1', correlationId: 'c', resolvedBy, decidedAt: at(minutes),
  resolvedAt: null, expiresAt: status === 'PENDING_APPROVAL' ? new Date(now + 1_800_000).toISOString() : null, actionArguments: {} });
const pending = [decision('d1', 'PENDING_APPROVAL'), decision('d2', 'PENDING_APPROVAL')];
const decisions = [...pending, decision('d3', 'VERIFIED', 'lea', 60), decision('d4', 'FAILED', 'Agent', 70), decision('d5', 'REJECTED', 'lea', 80)];
const cycle = { id: 'c1', startedAt: at(2), finishedAt: at(1), processesAnalysed: 8, anomaliesDetected: 3, decisionsTaken: 1, pendingApprovals: 0,
  events: [{ at: at(2), label: 'Cycle lancé', detail: '8 processus' }], failure: null };
const auditRow = (id, minutes, actor, result, decisionId = null) => ({ id, at: at(minutes), actor, action: `Geste ${id}`, processId: 'p0', decisionId,
  reason: 'motif', policyVersion: 'v1', result, correlationId: 'c', traceId: null });
const audit = [auditRow('a1', 3, 'lea', 'Déclaré'), auditRow('a2', 65, 'Agent', 'FAILED — outil refusé', 'd4'), auditRow('a3', 130, 'Agent', 'Échec')];
const measured = (value) => ({ measured: true, value, reason: null });
const envelope = (data) => ({ data, coverage: { complete: true }, warnings: [], truncated: false, unavailable: null });
const context = { inputFingerprint: 'i1', profileFingerprint: 'p1' };
const forecast = { seriesId: 's1',
  forecast: envelope(measured({ context, state: 'READY', strategy: 'TIMESFM', visibility: 'SHADOW', generatedAt: now, forecast: { outputUnit: 'messages',
    points: Array.from({ length: 12 }, (_, i) => ({ at: now + (i + 1) * 300_000, central: 400 + i * 20, q10: 380 + i * 20, q90: 420 + i * 20 })) } })),
  history: envelope(measured({ ...context, points: Array.from({ length: 30 }, (_, i) => ({ endAt: now - (30 - i) * 60_000, value: 100 + i * 10 })) })),
  quality: envelope(measured({ evaluatedPoints: 60, evaluatedThrough: now, timesfmMetrics: { mae: 12 }, baselineMae: { LAST_VALUE: 20 } })) };

const browser = await chromium.launch();
async function open(view, { viewport = DESKTOP, before } = {}) {
  const session = await browser.newContext({ viewport, reducedMotion: 'reduce' });
  const page = await session.newPage();
  page.setDefaultTimeout(10000);
  await throttle(session, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/supervision/overview', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, processes, processesMonitored: 8, processesOk: 4, processesWarning: 2, processesError: 1,
      processesUnknown: 1, alerts: [alert('x1', 'p0', 'ERROR'), alert('x2', 'p1', 'WARNING'), alert('x3', 'p4', 'WARNING')], pending,
      pendingApprovals: 2, anomaliesDetected: 3, lastCycle: cycle,
      incidents: [{ cycleId: 'c1', detectedAt: at(2), processCount: 2, processNames: ['Processus 0', 'Processus 1'], severity: 'ERROR',
        titles: ['A', 'B'], alertIds: ['x1', 'x2'] }],
      agent: { ...body.agent, state: 'OPERATIONAL', lastCycleAt: at(1), lastCycleId: 'c1', stateReason: null } } });
  });
  const answers = { 'supervision/history': history, 'supervision/decisions': decisions, 'supervision/cycles': [cycle], 'supervision/audit': audit,
    'forecasts/metrics': envelope([{ seriesId: 's1', metricId: 'Lag commandes', environment: 'prod', unit: 'messages' }]),
    'forecasts/breaches': envelope([{ windowEndAt: now + 2_400_000, generatedAt: now, ...context,
      threshold: { seriesId: 's1', threshold: 500, direction: 'ABOVE', visibility: 'SHADOW' } }]),
    'forecasts/series/s1': forecast };
  for (const [path, json] of Object.entries(answers)) await page.route(`**/api/agent/${path}`, (route) => route.fulfill({ json }));
  await page.route('**/api/agent/supervision/decisions/d1', (route) => route.fulfill({ json: pending[0] }));
  if (before) await before(page);
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector(`#view-${view}:not([hidden])`);
  return { context: session, page };
}

await check('1440 × 900 : processus, file à traiter et prochain risque se lisent sans défiler, la carte des flux est entamée', async () => {
  const { context: session, page } = await open('overview');
  await page.locator('#forecast-dashboard-content .forecast-chart.mini svg').waitFor();
  await page.locator('#overview-attention .attention-row').nth(4).waitFor();
  await page.waitForFunction(() => document.querySelector('#onboarding').hidden || document.querySelector('#onboarding').dataset.collapsed === 'true');
  const bottoms = await page.evaluate(() => Object.fromEntries(['#overview-processes table.grid', '#overview-attention .attention-rows',
    '#overview-flow-map', '#forecast-dashboard-content .forecast-chart.mini svg'].map((selector) => {
    const box = document.querySelector(selector).getBoundingClientRect();
    return [selector, selector === '#overview-flow-map' ? Math.round(box.top) : Math.round(box.bottom)];
  })));
  Object.entries(bottoms).forEach(([selector, bottom]) => assert.ok(bottom <= 900, `${selector} descend à ${bottom} px`));
  await session.close();
});

await check('la file ne tranche pas : « Décider » ouvre la fiche, où le risque précède l’approbation', async () => {
  const { context: session, page } = await open('overview');
  const row = page.locator('#overview-attention .attention-row').first();
  await row.waitFor();
  assert.equal(await page.locator('#overview-attention').getByRole('button', { name: /Approuver/ }).count(), 0);
  await row.getByRole('button', { name: 'Décider : Action d1' }).click();
  const actions = page.locator('#drawer-body .decision-actions');
  await actions.waitFor();
  assert.match(await actions.innerText(), /Niveau de risque[\s\S]*Approuver/);
  assert.match(await page.locator('#drawer-body').innerText(), /Appel exact/);
  await session.close();
});

await check('« Personnaliser » : un bloc déplacé reste à sa place au rechargement', async () => {
  const { context: session, page } = await open('overview');
  const ids = () => page.evaluate(() => [...document.querySelectorAll('#view-overview [data-dashboard-block]')]
    .sort((a, b) => Number(a.style.order) - Number(b.style.order)).map((node) => node.dataset.dashboardBlock));
  await page.locator('#dashboard-customizer summary').click();
  const before = await ids();
  assert.ok(before.indexOf('forecasts') > before.indexOf('flows'));
  await page.getByRole('button', { name: 'Monter Risques à venir' }).click();
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForSelector('#view-overview:not([hidden])');
  await page.waitForFunction(() => document.querySelector('[data-dashboard-block="hero"]').style.order);
  const after = await ids();
  assert.ok(after.indexOf('forecasts') < after.indexOf('flows'), `ordre conservé : ${after.join(', ')}`);
  await session.close();
});

await check('une disposition d’avant garde ses blocs masqués, pas un ordre qui n’a jamais été appliqué', async () => {
  const { context: session, page } = await open('overview', { before: (p) => p.addInitScript(() => localStorage.setItem('kex.agent.dashboard-layout',
    JSON.stringify([{ id: 'timeline', visible: true }, { id: 'brief', visible: false }, { id: 'hero', visible: true }]))) });
  await page.waitForFunction(() => document.querySelector('.agent-brief-panel').classList.contains('dashboard-user-hidden'));
  const order = await page.evaluate(() => ['hero', 'timeline'].map((id) => Number(document.querySelector(`[data-dashboard-block="${id}"]`).style.order)));
  assert.ok(order[0] < order[1], 'le déroulé du cycle passe devant la synthèse');
  await session.close();
});

await check('Activité : un rang par type, et un échec de l’agent ne s’affiche plus « OK »', async () => {
  const { context: session, page } = await open('activity');
  await page.locator('.activity-frieze').waitFor();
  assert.deepEqual(await page.locator('.frieze-row .frieze-label').allInnerTexts(), ['Alertes', 'Décisions', 'Opérateurs', 'Agent et système']);
  assert.match(await page.locator('.frieze-bars').nth(1).getAttribute('aria-label'), /^Décisions : 3 sur \d heures, dont 1 en erreur$/);
  const failed = page.locator('.activity-event', { hasText: 'Geste a2' });
  assert.equal(await failed.locator('.state-tag').getAttribute('data-state'), 'ERROR');
  assert.match(await failed.innerText(), /outil refusé/);
  assert.equal(await page.locator('.activity-event', { hasText: 'Geste a3' }).locator('.state-tag').getAttribute('data-state'), 'ERROR');
  await session.close();
});

await check('Activité : un audit illisible se dit, il ne passe pas pour une période calme', async () => {
  const { context: session, page } = await open('activity', { before: (p) => p.route('**/api/agent/supervision/audit', (route) =>
    route.fulfill({ status: 503, json: {} })) });
  await page.getByText(/Journal d’audit non lu/).waitFor();
  assert.equal(await page.locator('.frieze-unread').count(), 3);
  await session.close();
});

await check('Décisions : une ligne chacune, le diagnostic dans le panneau', async () => {
  const { context: session, page } = await open('decisions');
  const cards = page.locator('#decisions-list .decision-card');
  await cards.nth(4).waitFor();
  const heights = await cards.evaluateAll((nodes) => nodes.map((node) => Math.round(node.getBoundingClientRect().height)));
  assert.ok(heights.every((height) => height <= 90), `lignes de ${heights.join(', ')} px`);
  assert.doesNotMatch(await page.locator('#decisions-list').innerText(), /Diagnostic réservé/);
  await cards.first().getByRole('button', { name: /Comprendre la décision/ }).click();
  await page.locator('#drawer-body', { hasText: 'Diagnostic réservé au panneau' }).waitFor();
  await session.close();
});

await check('Performances : le devenir des décisions, et une lecture en échec qui se dit', async () => {
  let { context: session, page } = await open('agent');
  await page.click('[data-agent-tab="performance"]');
  const flow = page.locator('#performance svg.decision-flow');
  await flow.waitFor();
  assert.equal(await flow.getAttribute('aria-label'), '5 décisions : 1 approuvées par un humain, 1 exécutées seules, 2 en attente, '
    + '1 refusées ; issues : 1 résultat confirmé, 1 en échec');
  await session.close();
  ({ context: session, page } = await open('agent', { before: (p) => p.route('**/api/agent/supervision/decisions', (route) =>
    route.fulfill({ status: 503, json: {} })) }));
  await page.click('[data-agent-tab="performance"]');
  await page.getByText(/Décisions non lues/).waitFor();
  assert.match(await page.locator('#performance').innerText(), /Cycles exécutés/, 'le reste de la page demeure');
  await session.close();
});

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.log(`\n${problems.length} échec(s) :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log('\nVues denses vérifiées.');
