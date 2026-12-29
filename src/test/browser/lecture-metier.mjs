// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Lecture métier (lot 5 de la refonte) : ce qu'un superviseur doit lire sans connaître Kafka ni MCP.
// L'urgence passe avant la configuration, une décision se tranche sans JSON mais avec sa cible
// exacte, une fonction éteinte se dit en mots d'exploitant, la file d'incidents reste lisible.
// Vue d'ensemble et décisions simulées : la CI ne lance pas de cycle.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/lecture-metier.mjs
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
const alert = (id, processId, processName, severity, title, analysis) => ({ id, processId, processName, severity, title, analysis,
  probableCause: null, confidence: 0.8, recommendation: 'Relancer le consommateur', capability: 'RESTART_CONSUMER',
  pendingDecisionId: id === 'a-orders' ? 'D-1' : null, decisionIds: [], firstSeenAt: now, lastSeenAt: now, occurrences: 2,
  observations: [{ tool: 'kex_consumer_lag', summary: 'lag 18 400' }] });
const alerts = [
  alert('a-orders', 'order-integration', 'Order Integration', 'ERROR', 'Commandes non intégrées depuis 42 min',
    'Le groupe ne consomme plus : 18 400 messages en attente.'),
  alert('a-customers', 'customer-import', 'Customer Import', 'WARNING', 'Taux de rejet en hausse', '3 % de rejets.'),
];
const decision = { id: 'D-1', cycleId: 'c42', anomalyId: 'a-orders', processId: 'order-integration', processName: 'Order Integration',
  capability: 'RESTART_CONSUMER', objective: 'Rétablir l’intégration des commandes', context: 'Consommation arrêtée',
  action: 'Redémarrer order-processor', observations: alerts[0].observations, estimatedImpact: 'Interruption de 30 s',
  confidence: 0.88, status: 'PENDING_APPROVAL', result: null, policyVersion: 'v1', correlationId: 'x', resolvedBy: null,
  decidedAt: now, resolvedAt: null, expiresAt: null, actionArguments: { consumerGroup: 'order-processor-group' } };

// Contexte métier déclaré pour un seul des deux processus : l'autre ne doit rien recevoir d'inventé.
const business = [{ processId: 'order-integration', name: 'Order Integration', criticality: 'CRITICAL',
  impact: 'Commandes clients non expédiées', deadline: '10:00', zone: 'Europe/Paris',
  deadlineAt: new Date(Date.now() + 42 * 60_000 + 20_000).toISOString() }];

async function open(view, { urgent = true, width = 1440 } = {}) {
  const context = await browser.newContext({ viewport: { width, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/supervision/overview', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: urgent ? { ...body, alerts, pending: [decision], anomaliesDetected: 2, pendingApprovals: 1,
      processesWarning: 1, processesError: 1, processesUnknown: 0, business,
      incidents: [{ cycleId: 'c42', detectedAt: now, processCount: 2, processNames: ['Order Integration', 'Customer Import'],
        severity: 'ERROR', titles: alerts.map((item) => item.title), alertIds: ['a-orders', 'a-customers'] }] } : body });
  });
  await page.route('**/api/agent/supervision/alerts', (route) => route.fulfill({ json: urgent ? alerts : [] }));
  await page.route(/\/api\/agent\/supervision\/decisions(\?.*)?$/, (route) => route.fulfill({ json: [decision] }));
  await page.route('**/api/agent/supervision/decisions/D-1', (route) => route.fulfill({ json: decision }));
  await page.route('**/api/agent/supervision/decisions/D-1/call', (route) => route.fulfill({ json: {
    connection: 'kafka-explorer', tool: 'restart_consumer', governedOnly: false, risk: 'N2',
    arguments: [{ name: 'consumerGroup', value: 'order-processor-group', origin: 'proposé par le modèle' },
      { name: 'dryRun', value: false, origin: 'fixé par la liaison' }],
    highlights: [] } }));
  await page.route('**/api/agent/supervision/risks', (route) => route.fulfill({ json: { RESTART_CONSUMER: 'N2' } }));
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  return { context, page };
}

await check('une anomalie ou une approbation en attente replie « Premiers pas » ; on peut le rouvrir', async () => {
  const { context, page } = await open('overview');
  const onboarding = page.locator('#onboarding');
  await page.waitForFunction(() => document.querySelector('#onboarding')?.dataset.collapsed === 'true');
  assert.equal(await page.locator('#onboarding-steps').isVisible(), false, 'les étapes occupent encore le haut de page');
  const toggle = page.locator('#onboarding-toggle');
  assert.equal(await toggle.getAttribute('aria-expanded'), 'false');
  await toggle.click();
  await page.waitForFunction(() => document.querySelector('#onboarding').dataset.collapsed === 'false');
  assert.equal(await page.locator('#onboarding-steps').isVisible(), true);
  assert.equal(await toggle.textContent(), 'Replier');
  // Le compteur parle français : « warn » était le seul mot anglais de la synthèse.
  assert.doesNotMatch(await page.locator('#view-overview').innerText(), /\bwarn\b/);
  assert.ok(await onboarding.isVisible());
  await context.close();
});

await check('sans urgence, « Premiers pas » reste déplié et sans bouton pour le replier', async () => {
  const { context, page } = await open('overview', { urgent: false });
  await page.locator('#onboarding-steps .onboarding-step').first().waitFor();
  assert.equal(await page.locator('#onboarding-toggle').isHidden(), true);
  await context.close();
});

await check('une décision se tranche sans JSON, avec sa cible exacte et sa conséquence en clair', async () => {
  const { context, page } = await open('decisions');
  const card = page.locator('#view-decisions .decision-card, #view-decisions article').filter({ hasText: 'Rétablir l’intégration' }).first();
  await card.waitFor();
  const text = await card.innerText();
  assert.doesNotMatch(text, /\{"consumerGroup"/, 'du JSON dans la liste des décisions');
  assert.match(text, /Relancer la consommation/);
  await card.getByRole('button', { name: /Comprendre la décision/ }).click();
  const drawer = page.locator('#drawer-body');
  await drawer.locator('.decision-consequence').waitFor();
  // L'appel exact, tel que l'exécution le construira : l'argument fixé par la liaison apparaît avec
  // son origine, et pas seulement ce que le modèle a proposé.
  const parameters = drawer.locator('.planned-call[data-state="ready"] .action-parameters');
  // Il se lit par une seconde requête, après le tiroir : `allInnerTexts` n'attend pas, il rendrait [].
  await parameters.waitFor();
  assert.deepEqual(await parameters.locator('dt').allInnerTexts(), ['consumerGroup', 'dryRun']);
  assert.match(await parameters.locator('dd').first().innerText(), /^order-processor-group · proposé par le modèle$/);
  assert.match(await parameters.locator('dd').nth(1).innerText(), /fixé par la liaison/);
  assert.match(await drawer.locator('.planned-call-tool').innerText(), /restart_consumer sur kafka-explorer/);
  const consequence = await drawer.locator('.decision-consequence > p').first().innerText();
  assert.match(consequence, /« Redémarrer order-processor » sur Order Integration/);
  assert.doesNotMatch(consequence, /MCP/);
  await context.close();
});

await check('sur téléphone, le titre d’une décision garde sa ligne et l’étiquette d’état ne le recouvre pas', async () => {
  const { context, page } = await open('decisions', { width: 390 });
  const head = page.locator('#view-decisions .decision-card > header').first();
  await head.waitFor();
  const [title, tag] = await Promise.all([head.locator('h3').boundingBox(), head.locator('.state-tag').boundingBox()]);
  assert.ok(title.width >= 180, `titre sur ${Math.round(title.width)} px : cassé mot par mot`);
  const overlap = title.x < tag.x + tag.width && tag.x < title.x + title.width && title.y < tag.y + tag.height && tag.y < title.y + title.height;
  assert.ok(!overlap, 'l’étiquette d’état recouvre le titre');
  await context.close();
});

await check('impact métier : criticité, échéance et impact déclarés là où l’on tranche, rien pour un processus sans déclaration', async () => {
  const { context, page } = await open('overview');
  const line = page.locator('#view-overview .attention-row.approval .business-line');
  await line.waitFor();
  const text = await line.innerText();
  assert.match(text, /Criticité Critique/);
  assert.match(text, /Échéance 10:00 : il reste 4[12] min/);
  assert.match(text, /Impact déclaré : Commandes clients non expédiées/);
  await page.goto(`${BASE}/#/incidents`);
  const symptoms = page.locator('.incident-symptom');
  await symptoms.first().waitFor();
  assert.equal(await symptoms.filter({ hasText: 'Commandes non intégrées' }).locator('.business-line').count(), 1);
  assert.equal(await symptoms.filter({ hasText: 'Taux de rejet' }).locator('.business-line').count(), 0,
    'un processus sans déclaration reçoit un contexte métier');
  await context.close();
});

await check('la file d’incidents se lit sur toute la largeur de la carte, sans texte cassé mot par mot', async () => {
  const { context, page } = await open('incidents');
  const choice = page.locator('.incident-choice').first();
  await choice.waitFor();
  // Le titre élargissait la première colonne ; nature et décomptes, dans la seconde, tenaient sur
  // quelques dizaines de pixels et passaient à la ligne presque à chaque mot.
  for (const part of ['.muted', '.incident-choice-evidence']) {
    const box = await choice.locator(part).boundingBox();
    assert.ok(box.height < 24, `${part} sur ${Math.round(box.height)} px de haut : le texte se casse`);
  }
  const [tag, kind] = await Promise.all([choice.locator('.state-tag').boundingBox(), choice.locator('.incident-kind').boundingBox()]);
  assert.ok(Math.abs(tag.y - kind.y) < 8 && kind.x > tag.x, 'gravité et nature ne sont plus sur la même ligne');
  // Aucune décision ne vise Customer Import : l'impact n'est pas « à confirmer », il n'existe pas.
  assert.doesNotMatch(await page.locator('#view-incidents').innerText(), /À confirmer avant exécution/);
  await context.close();
});

await check('une fonction éteinte se dit en mots d’exploitant, la propriété repliée en détail technique', async () => {
  const { context, page } = await open('investigations');
  const state = page.locator('#investigation-list [data-empty-state]');
  await state.waitFor();
  assert.match(await state.innerText(), /Investigations automatiques désactivées/);
  const detail = state.locator('details.technical-detail');
  assert.equal(await detail.getAttribute('open'), null, 'le détail technique doit rester replié');
  assert.equal(await detail.locator('p').isVisible(), false);
  assert.match(await detail.textContent(), /kex\.agent\.investigation\.enabled/);
  await context.close();
});

for (const view of ['incidents', 'decisions']) {
  await check(`${view} : les titres ne sautent pas de niveau, un lecteur d’écran suit le plan de la page`, async () => {
    const { context, page } = await open(view);
    await page.locator(`#view-${view} h3`).first().waitFor();
    // Les titres visuellement masqués comptent : c'est le plan que lit un lecteur d'écran.
    const levels = await page.evaluate((id) => [...document.querySelectorAll(`#view-${id} h1, #view-${id} h2, #view-${id} h3, #view-${id} h4`)]
      .filter((h) => h.getClientRects().length && !h.closest('[hidden]')).map((h) => Number(h.tagName[1])), view);
    levels.forEach((level, index) => {
      if (index) assert.ok(level <= levels[index - 1] + 1, `saut de niveau : h${levels[index - 1]} puis h${level} (${levels.join(' ')})`);
    });
    await context.close();
  });
}

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.log(`\n${problems.length} échec(s) :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log('\nLecture métier vérifiée.');
