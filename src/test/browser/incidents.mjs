// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Incidents & anomalies (lot 3 de la refonte) : les alertes deviennent un onglet de la vue, et une
// concomitance de cycle se nomme « Regroupement corrélé », jamais incident établi. Vue d'ensemble et
// alertes simulées : la CI ne lance pas de cycle.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/incidents.mjs
import assert from 'node:assert/strict';
import { throttle } from './throttle.mjs';

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const BASE = process.env.KEX_AGENT_URL ?? 'http://localhost:8081';
const TOKEN = process.env.KEX_AGENT_API_KEY ?? 'ci-secret';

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

const browser = await chromium.launch();
const now = new Date().toISOString();
const alert = (id, processId, processName, severity) => ({ id, processId, processName, severity, title: `Retard ${processName}`,
  analysis: 'analyse', recommendation: null, firstSeenAt: now, lastSeenAt: now, occurrences: 1, observations: [] });
const alerts = [alert('a-orders', 'order-integration', 'Order Integration', 'ERROR'),
  alert('a-customers', 'customer-import', 'Customer Import', 'WARNING'),
  alert('a-alone', 'order-integration', 'Order Integration', 'WARNING')];
const incidents = [{ cycleId: 'c42', detectedAt: now, processCount: 2, processNames: ['Order Integration', 'Customer Import'],
  severity: 'ERROR', titles: ['Retard'], alertIds: ['a-orders', 'a-customers'] }];

async function open(view, setup = async () => {}) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/supervision/overview', async (route) => {
    // Une page fermée pendant la lecture dispose la réponse : ce n'est pas un échec du test.
    try {
      const response = await route.fetch();
      const body = await response.json();
      await route.fulfill({ response, json: { ...body, alerts, incidents, anomaliesDetected: alerts.length,
        agent: { ...body.agent, lastCycleAt: now, lastCycleId: 'c42' } } });
    } catch (error) {
      if (!/disposed|closed/i.test(error.message)) throw error;
    }
  });
  await page.route('**/api/agent/supervision/alerts', (route) => route.fulfill({ json: alerts }));
  await setup(page);
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  return { context, page };
}

await check('les alertes sont un onglet d’Incidents & anomalies, plus une entrée du rail', async () => {
  const { context, page } = await open('alerts');
  await page.locator('#view-alerts:not([hidden])').waitFor();
  assert.equal(await page.locator('.rail .nav-item[data-view="alerts"]').count(), 0);
  assert.equal(await page.locator('.nav-item[aria-current="page"]').getAttribute('data-view'), 'incidents');
  assert.equal(await page.locator('#view-alerts .view-tabs a[aria-current="page"]').innerText(), 'Alertes');
  // Le décompte des anomalies reste visible, porté par l'entrée Incidents.
  await page.waitForFunction(() => !document.querySelector('.nav-item[data-view="incidents"] #nav-alerts').hidden);
  // Les filtres suivent les onglets : ils filtrent la liste qu'on a choisie.
  const [tabs, filters] = await Promise.all([page.locator('#view-alerts .view-tabs').boundingBox(),
    page.locator('#operator-context').boundingBox()]);
  assert.ok(filters.y >= tabs.y + tabs.height, 'les filtres passent au-dessus des onglets');
  await page.locator('#view-alerts .view-tabs a', { hasText: 'Incidents' }).click();
  await page.locator('#view-incidents:not([hidden])').waitFor();
  assert.equal(await page.locator('#view-incidents .view-tabs a[aria-current="page"]').innerText(), 'Incidents');
  await context.close();
});

await check('une concomitance de cycle se lit « Regroupement corrélé », une alerte isolée « Alerte active »', async () => {
  const { context, page } = await open('incidents');
  const queue = page.locator('.incident-queue');
  await queue.locator('.incident-choice').first().waitFor();
  const kinds = await queue.locator('.incident-kind').allTextContents();
  assert.deepEqual(kinds, ['Regroupement corrélé', 'Alerte active']);
  assert.match(await page.locator('.incident-detail .panel-kicker').first().innerText(), /^Regroupement corrélé · cycle c42$/i);
  assert.doesNotMatch(await page.locator('#view-incidents').innerText(), /Incident probable/);
  await context.close();
});

await check('une alerte prise dans un regroupement y renvoie depuis l’onglet Alertes', async () => {
  const { context, page } = await open('alerts');
  const links = page.locator('#alerts-list .correlated-link');
  await links.first().waitFor();
  assert.equal(await links.count(), 2, 'seules les deux alertes du regroupement y renvoient');
  await links.first().click();
  await page.locator('#view-incidents:not([hidden])').waitFor();
  await page.locator('.incident-choice.selected').waitFor();
  assert.match(await page.locator('.incident-choice.selected').textContent(), /Regroupement corrélé/);
  assert.match(page.url(), /incident=cycle%3Ac42|incident=cycle:c42/);
  await context.close();
});

await check('la chronologie dessine les déploiements de la CI/CD et nomme les propriétaires déclarés d’un topic', async () => {
  const deployed = new Date(Date.parse(now) - 600_000).toISOString();
  const { context, page } = await open('incidents', async (page) => {
    await page.route('**/api/agent/kafka/deployments?*', (route) => route.fulfill({ json: { tool: 'kex_deployment_events',
      data: { status: 'READ', source: 'ops.deployments', events: [{ at: deployed, service: 'billing', version: '2.4.1',
        status: 'FAILED', actor: 'ci-bot', timeSource: 'PAYLOAD' }] }, coverage: { stopReason: 'EXHAUSTED' }, warnings: [] } }));
    await page.route('**/api/agent/kafka/topics', (route) => route.fulfill({ json: { topics: [{ name: 'demo.orders' }] } }));
    await page.route('**/api/agent/kafka/changes?*', (route) => route.fulfill({ json: { tool: 'kex_recent_changes',
      data: { changes: [] }, coverage: { stopReason: 'EXHAUSTED' }, warnings: [] } }));
    // La topologie est éteinte sur l'agent de la CI : whoami la déclare allumée pour cette vue seulement.
    await page.route('**/api/agent/whoami', async (route) => {
      const response = await route.fetch();
      const body = await response.json();
      await route.fulfill({ response, json: { ...body, features: { ...(body.features || {}), topology: true } } });
    });
    await page.route('**/api/agent/topology', (route) => route.fulfill({ json: { origin: 'declared', topics: ['demo.orders'],
      services: [{ service: 'checkout', owner: 'team-paiement', produces: ['demo.orders'], consumes: [] }] } }));
  });
  const lanes = page.locator('.incident-lanes');
  await lanes.locator('.timeline-lane-label', { hasText: 'Déploiements' }).waitFor();
  assert.match(await lanes.locator('.timeline-event[data-state="ERROR"] title', { hasText: 'billing 2.4.1' }).first().textContent(),
    /par ci-bot/);
  assert.match(await lanes.locator('figcaption').innerText(), /pas une cause/);
  const select = lanes.locator('.incident-changes select');
  await select.focus();
  await select.locator('option[value="demo.orders"]').waitFor({ state: 'attached' });
  await select.selectOption('demo.orders');
  await lanes.locator('.incident-changes button[type="submit"]').click();
  const owners = lanes.locator('.incident-owners-list');
  await owners.waitFor();
  await owners.getByText('team-paiement').waitFor();
  assert.match(await owners.textContent(), /pas un responsable affecté/);
  // Les changements lus ne font pas disparaître la piste des déploiements.
  await lanes.locator('.timeline-lane-label', { hasText: 'Changements Kafka' }).waitFor();
  assert.equal(await lanes.locator('.timeline-lane-label', { hasText: 'Déploiements' }).count(), 1);
  await context.close();
});

await check('sans source de déploiements, aucune piste vide : la chronologie dit qu’il n’y a pas de source', async () => {
  const { context, page } = await open('incidents', (page) => page.route('**/api/agent/kafka/deployments?*',
    (route) => route.fulfill({ json: { tool: 'kex_deployment_events',
      data: { status: 'NOT_CONFIGURED', events: [] }, coverage: { stopReason: 'PARTIAL_FAILURE' }, warnings: [] } })));
  const caption = page.locator('.incident-lanes figcaption');
  await page.waitForFunction(() => /aucune source déclarée/.test(document.querySelector('.incident-lanes figcaption')?.textContent || ''));
  assert.match(await caption.innerText(), /explorer\.mcp\.deployments\.topic/);
  assert.equal(await page.locator('.incident-lanes .timeline-lane-label', { hasText: 'Déploiements' }).count(), 0);
  await context.close();
});

await check('la chronologie ouvre la fiche : avant l’action recommandée et les symptômes', async () => {
  const { context, page } = await open('incidents');
  await page.locator('.incident-lanes .timeline-svg').waitFor();
  const heads = await page.$$eval('.incident-detail h3', (nodes) => nodes.map((node) => node.textContent.trim()));
  assert.equal(heads[0], 'Chronologie', heads.join(' · '));
  assert.ok(heads.length > 1, 'les sections suivantes doivent rester');
  await context.close();
});

await check('la chronologie d’un incident n’est listée qu’une fois, sous le dessin', async () => {
  const { context, page } = await open('incidents');
  await page.locator('.incident-lanes .timeline-list').waitFor();
  assert.equal(await page.locator('.incident-detail ol.timeline').count(), 0);
  assert.match(await page.locator('.incident-lanes .timeline-list').textContent(), /Retard Order Integration/);
  await context.close();
});

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.log(`\n${problems.length} échec(s) :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log('\nIncidents et alertes vérifiés.');
