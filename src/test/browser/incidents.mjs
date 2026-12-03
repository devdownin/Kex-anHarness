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

async function open(view) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/supervision/overview', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, alerts, incidents, anomaliesDetected: alerts.length,
      agent: { ...body.agent, lastCycleAt: now, lastCycleId: 'c42' } } });
  });
  await page.route('**/api/agent/supervision/alerts', (route) => route.fulfill({ json: alerts }));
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

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.log(`\n${problems.length} échec(s) :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log('\nIncidents et alertes vérifiés.');
