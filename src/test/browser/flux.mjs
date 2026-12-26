// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Flux & intégrations et Applications & services (lot 2 de la refonte) : le tiroir d'un topic se lit
// comme la chaîne producteurs → topic → groupes → services aval, chaque élément avec son origine ;
// une DLQ se diagnostique contre une source choisie ; les services déclarés et leurs dépendances.
// Les réponses Kafka et de topologie sont simulées : la CI ne démarre ni broker ni serveur MCP.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/flux.mjs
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
const measured = (value) => ({ value, measured: true });
const topics = { topics: [
  { name: 'orders', partitions: 6, records: measured(1200), lastActivityMs: measured(Date.now()), deadLetter: false },
  { name: 'orders.dlt', partitions: 1, records: measured(17), lastActivityMs: measured(Date.now()), deadLetter: true },
], coverage: { complete: true, stopReason: 'EXHAUSTED', notReached: [] }, warnings: [], truncated: false, unavailable: null };
const lag = { topic: 'orders', groups: [
  { groupId: 'order-processor-group', state: 'STABLE', type: 'CONSUMER', recordLag: measured(3), lagMillis: measured(900),
    partitionsWithoutCommit: 0, verdict: 'CAUGHT_UP' },
  { groupId: 'adhoc-reader', state: 'EMPTY', type: 'CLASSIC', recordLag: { measured: false, reason: 'aucun commit' },
    lagMillis: { measured: false }, partitionsWithoutCommit: 6, verdict: 'NOT_MEASURED' },
], groupsExamined: 2, groupsInCluster: 2, worstVerdict: 'NOT_MEASURED', coverage: { complete: true }, warnings: [], truncated: false };
const activity = { tool: 'kex_topic_activity', data: { topics: [
  { topic: 'autre', verdict: 'ACTIVE' },
  { topic: 'orders', verdict: 'SILENT', messages: { measured: false, reason: 'partition 2 illisible' }, lastOffset: null },
] }, coverage: { complete: false, stopReason: 'TIME_BUDGET', notReached: ['partition 2'] }, warnings: [], truncated: false, unavailable: null };
const declaredTopic = { topic: 'orders', partitions: 6,
  producers: [{ service: 'checkout', origin: 'declared' }],
  consumers: [
    { consumer_group: 'order-processor-group', service: 'order-processor', downstream_dependencies: ['pg-orders'],
      verdict: 'CAUGHT_UP', origin: 'declared+observed' },
    { consumer_group: 'adhoc-reader', service: null, downstream_dependencies: [], verdict: 'NOT_MEASURED', origin: 'observed' },
  ],
  not_observed: ['rétention : non rendue par kex_describe_topic'] };
const overview = { origin: 'declared', topics: ['orders', 'orders.validated'], services: [
  { service: 'order-processor', owner: 'team-orders', produces: ['orders.validated'], consumes: ['orders'],
    consumer_groups: ['order-processor-group'], depends_on: ['pg-orders'], neighbours: ['orders', 'pg-orders'], origin: 'declared' },
] };

async function open(view, { topology = true, routes = {} } = {}) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  const requests = [];
  page.on('request', (request) => requests.push(request.url()));
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/whoami', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, features: { ...body.features, topology } } });
  });
  await page.route('**/api/agent/kafka/topics', (route) => route.fulfill({ json: topics }));
  await page.route('**/api/agent/kafka/topics/*/lag', (route) => route.fulfill({ json: lag }));
  await page.route('**/api/agent/kafka/topics/*/activity', routes.activity || ((route) => route.fulfill({ json: activity })));
  await page.route('**/api/agent/kafka/topics/*/dlq?*', (route) => route.fulfill({ json: { tool: 'kex_dlq_diagnosis',
    data: { queueTopic: 'orders.dlt', sourceTopic: 'orders', records: measured(17) }, coverage: { complete: true },
    warnings: [], truncated: false, unavailable: null } }));
  await page.route('**/api/agent/topology/topics/*', (route) => route.fulfill({ json: declaredTopic }));
  await page.route('**/api/agent/topology/services/*', (route) => route.fulfill({ json: overview.services[0] }));
  await page.route('**/api/agent/topology', (route) => route.fulfill({ json: overview }));
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  return { context, page, requests };
}

await check('Flux & intégrations : le cluster Kafka vient avant les connexions MCP', async () => {
  const { context, page } = await open('integrations');
  await page.locator('#view-integrations:not([hidden])').waitFor();
  assert.equal(await page.locator('#view-integrations h1').textContent(), 'Flux & intégrations');
  // La carte des flux puis le cluster : Kafka d'abord, les connexions MCP ensuite.
  const panels = await page.$$eval('#view-integrations > section.panel', (nodes) => nodes.slice(0, 2).map((node) => node.id));
  assert.deepEqual(panels, ['flow-map-panel', 'kafka-panel']);
  await context.close();
});

/** Les blocs de la vue réellement affichés, par onglet déclaré. */
const shownSections = (page) => page.$$eval('#view-integrations [data-integrations-section]',
  (nodes) => [...new Set(nodes.filter((node) => node.getClientRects().length).map((node) => node.dataset.integrationsSection))]);
const currentTab = (page, name) => page.locator('#integrations-tabs a[aria-current="page"]', { hasText: name }).waitFor();

await check('Flux & intégrations : un onglet ne montre que ses panneaux, et l’adresse le rouvre', async () => {
  const { context, page } = await open('integrations');
  await currentTab(page, 'Flux Kafka');
  assert.deepEqual(await shownSections(page), ['flux']);
  // Aucun panneau n'échappe aux onglets : un bloc sans onglet resterait affiché sous les trois.
  assert.equal(await page.locator('#view-integrations > section:not([data-integrations-section])').count(), 0);

  await page.locator('#integrations-tabs a', { hasText: 'Connexions MCP' }).click();
  await currentTab(page, 'Connexions MCP');
  assert.match(page.url(), /onglet=mcp/);
  assert.deepEqual(await shownSections(page), ['mcp']);

  await page.locator('#integrations-tabs a', { hasText: 'Agents A2A' }).click();
  await currentTab(page, 'Agents A2A');
  await page.reload({ waitUntil: 'domcontentloaded' });
  await currentTab(page, 'Agents A2A');
  assert.deepEqual(await shownSections(page), ['a2a']);
  await page.goBack();
  await currentTab(page, 'Connexions MCP');
  await context.close();
});

await check('Flux & intégrations : une recherche mène aux connexions MCP, et l’effacer y reste', async () => {
  // Les liens « Voir la connexion » posent `q` sans onglet : ils ne doivent pas ouvrir les flux.
  const { context, page } = await open('integrations?q=introuvable');
  await currentTab(page, 'Connexions MCP');
  assert.equal(await page.locator('#tools-search').inputValue(), 'introuvable');
  await page.locator('#tools-search').fill('');
  await page.waitForFunction(() => !location.hash.includes('q='));
  await currentTab(page, 'Connexions MCP');
  assert.deepEqual(await shownSections(page), ['mcp']);
  await context.close();
});

await check('la carte des flux relie topics, groupes et services, chaque lien avec son origine', async () => {
  const { context, page } = await open('integrations');
  const map = page.locator('#flow-map .flow-map-svg');
  await map.waitFor();
  const edge = (from, to) => page.locator(`#flow-map .flow-edge[data-from="${from}"][data-to="${to}"]`);
  // Déclaré (service order-processor, un seul groupe) et observé (kex_consumer_lag) : les deux.
  assert.equal(await edge('topic:orders', 'group:order-processor-group').getAttribute('data-origin'), 'declared+observed');
  assert.equal(await edge('topic:orders', 'group:adhoc-reader').getAttribute('data-origin'), 'observed');
  assert.equal(await edge('producer:order-processor', 'topic:orders.validated').getAttribute('data-origin'), 'declared');
  // Le verdict de l'outil se lit sur le groupe, en glyphe et en texte, pas en couleur seule.
  const adhoc = page.locator('#flow-map .flow-node[data-id="group:adhoc-reader"]');
  assert.equal(await adhoc.getAttribute('data-state'), 'UNKNOWN');
  assert.match(await adhoc.getAttribute('aria-label'), /retard : Retard non mesuré/);
  // Un clic surligne le rayon d'impact, en amont comme en aval.
  await page.locator('#flow-map .flow-node[data-id="topic:orders"]').click();
  assert.match(await map.getAttribute('class'), /has-selection/);
  assert.match(await page.locator('#flow-map .flow-node[data-id="dependency:pg-orders"]').getAttribute('class'), /in-reach/);
  assert.match(await page.locator('#flow-map .flow-map-status').innerText(), /topic orders : \d+ nœud\(s\) relié\(s\)/);
  // Entrée ouvre le tiroir du topic.
  await page.locator('#flow-map .flow-node[data-id="topic:orders"]').press('Enter');
  await page.locator('#drawer-body .flow-chain').waitFor();
  await context.close();
});

await check('le rattrapage projeté d’un groupe se lit contre une échéance, sans lecture avant l’ouverture', async () => {
  const now = Date.now();
  const calls = [];
  const { context, page } = await open('integrations', { routes: {} });
  await page.route('**/api/agent/kafka/topics/*/groups/*/catch-up', (route) => { calls.push('catch-up'); return route.fulfill({ json: {
    tool: 'kex_catch_up_estimate', data: { backlogRecords: measured(5400), productionRate: measured(12.5), consumptionRate: measured(16),
      estimatedCatchUpAt: measured(new Date(now + 1_500_000).toISOString()), verdict: 'CATCHING_UP', windowEnd: new Date(now).toISOString() },
    coverage: { complete: true, stopReason: 'EXHAUSTED' }, warnings: [], truncated: false, unavailable: null } }); });
  await page.route('**/api/agent/kafka/topics/*/groups/*/trend', (route) => { calls.push('trend'); return route.fulfill({ json: {
    tool: 'kex_consumer_lag_trend', data: { currentLag: measured(5400), previousLag: measured(6100), measuredAtMs: now,
      previousAtMs: measured(now - 600_000) }, coverage: { complete: true }, warnings: [], truncated: false, unavailable: null } }); });
  await page.getByRole('button', { name: 'Flux du topic orders', exact: true }).click();
  const drawer = page.locator('#drawer-body');
  const panel = drawer.locator('details.catch-up').first();
  await panel.waitFor();
  assert.deepEqual(calls, [], 'chaque lecture est un appel MCP : rien avant l’ouverture');
  await panel.locator('summary').click();
  await panel.locator('.catch-up-chart').waitFor();
  assert.equal(await panel.locator('.catch-up-chart .projection').count(), 1, 'la projection est dessinée en pointillé');
  assert.equal(await panel.locator('.catch-up-chart .observed-point').count(), 2, 'deux relevés observés, aucun inventé');
  assert.match(await panel.innerText(), /Rattrape/);
  await context.close();
});

await check('le tiroir d’un topic se lit producteurs → topic → groupes → services aval, avec l’origine', async () => {
  const { context, page } = await open('integrations');
  await page.getByRole('button', { name: 'Flux du topic orders', exact: true }).click();
  const drawer = page.locator('#drawer-body');
  await drawer.locator('.flow-chain').waitFor();
  const stages = await drawer.locator('.flow-stage > h3').allInnerTexts();
  assert.deepEqual(stages.map((text) => text.toLowerCase()),
    ['producteurs', 'topic', 'groupes consommateurs', 'services aval', 'non observé']);
  const text = await drawer.innerText();
  assert.match(text, /checkout\s*Déclaré/);
  // L'activité ne montre que la ligne du topic ouvert, et une mesure absente n'est pas zéro.
  assert.match(text, /SILENT/);
  assert.doesNotMatch(text, /ACTIVE/, 'la ligne d’un autre topic ne doit pas être montrée');
  assert.match(text, /Relevé partiel : budget de temps épuisé/);
  assert.equal(await drawer.locator('.reading .unmeasured', { hasText: 'non mesuré' }).count(), 1);
  assert.equal(await drawer.locator('.reading .unmeasured', { hasText: 'non rendu' }).count(), 1);
  // Le service derrière un groupe n'est connu que déclaré ; un groupe observé seul reste anonyme.
  const card = drawer.locator('article.card', { hasText: 'order-processor-group' });
  assert.equal(await card.locator('.origin-tag').getAttribute('data-origin'), 'declared+observed');
  assert.equal(await drawer.locator('article.card', { hasText: 'adhoc-reader' }).locator('.origin-tag').innerText(), 'Observé');
  assert.match(text, /order-processor\s*Déclaré et observé\s*→ pg-orders/);
  assert.match(text, /rétention : non rendue/);
  assert.equal(await drawer.locator('.flow-stage', { hasText: 'File d’erreurs' }).count(), 0, 'pas de DLQ pour un topic ordinaire');
  await context.close();
});

await check('une lecture en échec se dit à sa place sans emporter les groupes', async () => {
  const { context, page } = await open('integrations', { routes: {
    activity: (route) => route.fulfill({ status: 500, json: { detail: 'panne simulée' } }),
  } });
  await page.getByRole('button', { name: 'Flux du topic orders', exact: true }).click();
  const drawer = page.locator('#drawer-body');
  await drawer.locator('.flow-chain').waitFor();
  assert.equal(await drawer.locator('.flow-stage', { hasText: 'Topic' }).first().locator('[data-error-state], .state.error').count() > 0, true);
  assert.equal(await drawer.locator('article.card').count(), 2);
  await context.close();
});

await check('topologie éteinte : producteurs et services aval le disent, les groupes restent lisibles', async () => {
  const { context, page, requests } = await open('integrations', { topology: false });
  await page.getByRole('button', { name: 'Flux du topic orders', exact: true }).click();
  const drawer = page.locator('#drawer-body');
  await drawer.locator('.flow-chain').waitFor();
  assert.equal(await drawer.getByText('Topologie non déclarée.').count(), 2);
  assert.equal(await drawer.locator('article.card').count(), 2);
  assert.equal(await drawer.locator('.origin-tag').count(), 0, 'aucune origine sans topologie');
  assert.equal(requests.some((url) => url.includes('/api/agent/topology')), false, 'une fonction éteinte ne s’interroge pas');
  await context.close();
});

await check('une DLQ se diagnostique contre une source choisie, jamais devinée', async () => {
  const { context, page, requests } = await open('integrations');
  await page.getByRole('button', { name: 'Flux du topic orders.dlt', exact: true }).click();
  const stage = page.locator('#drawer-body .flow-stage', { hasText: 'File d’erreurs' });
  await stage.waitFor();
  assert.equal(await page.inputValue('#dlq-source'), '', 'aucune source présélectionnée');
  assert.deepEqual(await page.$$eval('#dlq-source option', (nodes) => nodes.map((node) => node.value)), ['', 'orders']);
  await stage.getByRole('button', { name: 'Diagnostiquer' }).click();
  await stage.getByText('Choisir le topic source').waitFor();
  assert.equal(requests.some((url) => url.includes('/dlq')), false);
  await page.selectOption('#dlq-source', 'orders');
  await stage.getByRole('button', { name: 'Diagnostiquer' }).click();
  await stage.locator('.reading[data-tool="kex_dlq_diagnosis"]').waitFor();
  assert.ok(requests.some((url) => url.endsWith('/api/agent/kafka/topics/orders.dlt/dlq?source=orders')));
  await context.close();
});

await check('Applications & services : services déclarés et dépendances directes', async () => {
  const { context, page } = await open('processes');
  await page.locator('#view-processes:not([hidden])').waitFor();
  assert.equal(await page.locator('#view-processes h1').innerText(), 'Applications & services');
  const panel = page.locator('#topology-services');
  await panel.locator('table').waitFor();
  assert.match(await panel.innerText(), /team-orders[\s\S]*pg-orders[\s\S]*Déclaré/);
  await panel.getByRole('button', { name: 'Dépendances du service order-processor' }).click();
  const drawer = page.locator('#drawer-body');
  await drawer.locator('.topology-service').waitFor();
  assert.match(await drawer.innerText(), /Voisins directs[\s\S]*orders, pg-orders/);
  assert.match(page.url(), /service=order-processor/);
  await context.close();
});

await check('Applications & services : une topologie éteinte n’est pas une topologie vide', async () => {
  const { context, page } = await open('processes', { topology: false });
  await page.locator('#topology-services [data-empty-state]').waitFor();
  assert.match(await page.textContent('#topology-services'), /kex\.agent\.investigation\.enabled/);
  await context.close();
});

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.log(`\n${problems.length} échec(s) :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log('\nFlux et services vérifiés.');
