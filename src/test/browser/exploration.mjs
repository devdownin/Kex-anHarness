// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Explorer pendant un incident : trouver un topic ou un groupe par son nom, et ouvrir le flux que cite
// une preuve sans perdre l'incident. Les réponses du broker et la supervision sont simulées.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/exploration.mjs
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
    problems.push(`  ✗ ${name}\n      ${error.message.split('\n').slice(0, 3).join(' ')}`);
  }
}

const browser = await chromium.launch();
const ago = (minutes) => new Date(Date.now() - minutes * 60_000).toISOString();
const measured = (value) => ({ value, measured: true, reason: null });
const coverage = { stopReason: 'EXHAUSTED', notScanned: [] };
const TOPICS = ['facturation.demandes', 'facturation.demandes.dlt', ...Array.from({ length: 12 }, (_, i) => `stock-${i}`)];
const alert = { id: 'a1', processId: 'facturation', processName: 'Facturation', title: 'Facturation en retard',
  severity: 'ERROR', occurrences: 4, firstSeenAt: ago(60), lastSeenAt: ago(3), confidence: 0.8,
  analysis: 'Le groupe facturier ne lit plus.', probableCause: null, recommendation: 'Relancer', decisionIds: [],
  pendingDecisionId: null, observations: [
    { label: 'Retard', value: '5 400 messages sur facturation.demandes', tool: 'kex_consumer_lag' },
    { label: 'Ancien nom', value: 'facturation.demande', tool: 'kex_consumer_lag' }] };

async function open(view, { unavailable = null } = {}) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  const kafka = [];
  await page.route('**/api/agent/supervision/overview', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, alerts: [alert], incidents: [], pending: [], anomaliesDetected: 1,
      processesMonitored: 1, agent: { ...body.agent, lastCycleAt: ago(3), lastCycleId: 'c42' } } });
  });
  await page.route('**/api/agent/supervision/alerts', (route) => route.fulfill({ json: [alert] }));
  await page.route('**/api/agent/topology**', (route) => route.fulfill({ status: 404, json: {} }));
  await page.route('**/api/agent/kafka/**', (route) => {
    const path = new URL(route.request().url()).pathname;
    kafka.push(path);
    const topic = decodeURIComponent(path.split('/topics/')[1]?.split('/')[0] ?? '');
    if (path.endsWith('/kafka/topics')) {
      return route.fulfill({ json: { unavailable, truncated: false, coverage, warnings: [], topics: unavailable ? []
        : TOPICS.map((name) => ({ name, deadLetter: name.endsWith('.dlt'), partitions: 3, records: measured(10), lastActivityMs: measured(Date.now()) })) } });
    }
    if (path.endsWith('/lag')) {
      const groups = topic === 'facturation.demandes' ? ['archivage', 'facturier'] : [];
      return route.fulfill({ json: { topic, groupsExamined: 2, groupsInCluster: 2, worstVerdict: null, coverage, warnings: [],
        truncated: false, unavailable: null, groups: groups.map((groupId) => ({ groupId, state: 'STABLE', type: 'consumer',
          verdict: groupId === 'facturier' ? 'STALLED' : 'CAUGHT_UP', recordLag: measured(5400), lagMillis: measured(1000) })) } });
    }
    return route.fulfill({ json: { data: { topics: [{ topic }] }, coverage, warnings: [], truncated: false, unavailable: null } });
  });
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  return { context, page, kafka };
}

await check('Ctrl+K trouve un groupe par son nom et ouvre son retard ; ouvrir la palette ne lit pas le broker', async () => {
  const { context, page, kafka } = await open('decisions');
  await page.locator('#view-decisions').waitFor();
  await page.keyboard.press('Control+k');
  await page.locator('#command-query').fill('f');
  // La mise en route lit la liste des topics au démarrage ; la recherche, elle, lit aussi les groupes.
  assert.deepEqual(kafka.filter((path) => path.endsWith('/lag')), []);
  await page.locator('#command-query').fill('facturier');
  await page.locator('.command-result', { hasText: 'Groupe · facturation.demandes' }).waitFor();
  // Quatorze topics, douze lus : la palette dit ce qu'elle n'a pas regardé.
  assert.match(await page.locator('#command-status').textContent(), /relevés sur 12 topic\(s\) sur 14/);
  await page.keyboard.press('Enter');
  await page.locator('#drawer .card[data-focused]', { hasText: 'facturier' }).waitFor();
  assert.match(page.url(), /topic=facturation\.demandes&groupe=facturier/);
  await context.close();
});

await check('Ctrl+K distingue le topic de son rebut, limite la liste et garde la ligne choisie', async () => {
  const { context, page } = await open('decisions');
  await page.keyboard.press('Control+k');
  await page.locator('#command-query').fill('facturation.demandes');
  await page.locator('.command-result', { hasText: 'Topic de rebut' }).waitFor();
  await page.locator('#command-query').fill('stock-');
  await page.locator('#command-status', { hasText: '4 autre(s)' }).waitFor();
  assert.equal(await page.locator('.command-result', { hasText: 'stock-' }).count(), 8);
  await context.close();
});

await check('Un broker illisible se dit, il ne passe pas pour un cluster vide', async () => {
  const { context, page } = await open('decisions', { unavailable: 'serveur injoignable' });
  await page.keyboard.press('Control+k');
  await page.locator('#command-query').fill('facturier');
  await page.locator('#command-status', { hasText: 'non relevés : serveur injoignable' }).waitFor();
  await context.close();
});

await check('Une preuve ouvre son topic par-dessus l’incident ; un nom approchant n’est pas un lien', async () => {
  const { context, page } = await open('incidents');
  await page.locator('.evidence-node summary').first().click();
  const topic = page.locator('.evidence-node .observations .kafka-link');
  await topic.waitFor();
  assert.deepEqual(await topic.allTextContents(), ['facturation.demandes']);
  await topic.click();
  await page.locator('#drawer .flow-chain').waitFor();
  assert.match(page.url(), /#\/incidents\?.*topic=facturation\.demandes/);
  await page.locator('#drawer-close').click();
  assert.equal(await page.locator('#view-incidents').isVisible(), true);
  assert.doesNotMatch(page.url(), /topic=/);
  await context.close();
});

await check('Depuis la fiche d’alerte, le groupe s’ouvre puis Retour rend la fiche', async () => {
  const { context, page } = await open('alerts?alerte=a1');
  await page.locator('#drawer .evidence-text .kafka-link', { hasText: 'facturier' }).click();
  await page.locator('#drawer .card[data-focused]', { hasText: 'facturier' }).waitFor();
  await page.goBack();
  await page.locator('#drawer-title', { hasText: 'Facturation en retard' }).waitFor();
  assert.doesNotMatch(page.url(), /topic=|groupe=/);
  await context.close();
});

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}
