// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Échelle de risque N0–N3 (lot 4 de la refonte) : un seul référentiel, déclaré par capacité et jamais
// deviné, porté par la file d'approbation et la matrice d'autonomie. Niveaux et décision simulés.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/risk.mjs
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
const risks = { NOTIFY: 'N2', CREATE_INCIDENT: null, RESTART_CONSUMER: 'N3', REPLAY_MESSAGES: 'N1',
  MODIFY_CONFIGURATION: null, DECLARE_ANOMALY: null, CLEAR_ANOMALY: null };
const decision = { id: 'D-1', cycleId: 'c1', anomalyId: 'a1', processId: 'order-integration', processName: 'Order Integration',
  capability: 'RESTART_CONSUMER', objective: 'Relancer le consommateur', context: 'lag', action: 'Redémarrer order-consumer',
  observations: [], estimatedImpact: 'coupure de 30 s', confidence: 0.9, status: 'PENDING_APPROVAL', result: null,
  policyVersion: 'v1', correlationId: 'x', resolvedBy: null, decidedAt: now, resolvedAt: null, expiresAt: null, actionArguments: {} };

async function open(view, { riskStatus = 200 } = {}) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/supervision/risks', (route) => riskStatus === 200
    ? route.fulfill({ json: risks }) : route.fulfill({ status: riskStatus, json: { detail: 'panne' } }));
  await page.route('**/api/agent/supervision/decisions/D-1', (route) => route.fulfill({ json: decision }));
  await page.route('**/api/agent/supervision/policy', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, mode: 'AUTOMATIC',
      autonomy: { ...body.autonomy, NOTIFY: 'AUTOMATIC', RESTART_CONSUMER: 'AUTOMATIC', REPLAY_MESSAGES: 'AUTOMATIC' } } });
  });
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  return { context, page };
}

await check('la décision à approuver porte son niveau ; N3 se dit bloqué avant même l’approbation', async () => {
  const { context, page } = await open('decisions?decision=D-1');
  const drawer = page.locator('#drawer-body');
  const tag = drawer.locator('.decision-risk .risk-tag');
  await tag.waitFor();
  assert.equal(await tag.getAttribute('data-risk'), 'N3');
  assert.equal(await tag.textContent(), 'N3 · Critique');
  assert.match(await drawer.locator('.decision-risk').innerText(), /Interdite à l’agent/);
  await drawer.getByRole('button', { name: /^Approuver/ }).click();
  const dialog = page.locator('#confirm');
  await dialog.locator('#confirm-body').getByText('N3 · Critique').waitFor();
  assert.match(await dialog.innerText(), /le serveur bloquera l’exécution/);
  await dialog.getByRole('button', { name: 'Annuler' }).click();
  await context.close();
});

await check('une échelle illisible se dit « non lue », jamais « non déclarée »', async () => {
  const { context, page } = await open('decisions?decision=D-1', { riskStatus: 500 });
  const tag = page.locator('#drawer-body .decision-risk .risk-tag');
  await tag.waitFor();
  assert.equal(await tag.textContent(), 'Niveau non lu');
  await context.close();
});

await check('Agent & MCP : la matrice lit le niveau déclaré et en tire l’autonomie effective', async () => {
  const { context, page } = await open('agent');
  assert.equal(await page.locator('#view-agent h1').textContent(), 'Agent & MCP');
  await page.locator('[data-agent-tab="capabilities"]').click();
  const matrix = page.locator('#capability-matrix');
  await matrix.locator('table').waitFor();
  const rows = await matrix.locator('tbody tr').allInnerTexts();
  const restart = rows.find((text) => text.includes('N3'));
  assert.ok(restart, 'aucune ligne N3');
  assert.match(restart.replace(/\s+/g, ' '), /N3 · Critique Automatique ✕ Interdit —$/);
  const notify = rows.find((text) => text.includes('N2'));
  assert.match(notify.replace(/\s+/g, ' '), /N2 · Modéré Automatique \S* ?Validation humaine —/);
  assert.ok(rows.some((text) => text.includes('Niveau non déclaré')), 'un niveau absent doit se dire non déclaré');
  assert.equal(await matrix.locator('.risk-scale li').count(), 4);
  await context.close();
});

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.log(`\n${problems.length} échec(s) :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log('\nÉchelle de risque vérifiée.');
