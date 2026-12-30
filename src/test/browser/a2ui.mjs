// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Les vues A2UI de kex_consumer_lag, kex_trace_key, kex_dlq_diagnosis, pending_decisions, kafka_topology_crosscheck et des outils Argos Architect, dessinées par la vraie console à partir des
// vues que le serveur produit (src/test/resources/a2ui/*.view.json, gardées à jour par les tests des
// présentateurs). Le flux du chat et la route des actions sont simulés : ce qui se vérifie ici est le
// rendu et le cycle d'un bouton.
//
//   PLAYWRIGHT_MODULE=… node src/test/browser/a2ui.mjs
//   KEX_SCREENSHOT_DIR=/tmp/captures …   capture la réponse, en clair et sur téléphone
import assert from 'node:assert/strict';
import { mkdir, readFile } from 'node:fs/promises';

const playwright = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const BASE = process.env.KEX_AGENT_URL ?? 'http://localhost:8081';
const TOKEN = process.env.KEX_AGENT_API_KEY ?? 'ci-secret';
const SHOTS = process.env.KEX_SCREENSHOT_DIR;
if (SHOTS) await mkdir(SHOTS, { recursive: true });

const view = JSON.parse(await readFile(new URL('../resources/a2ui/kex_consumer_lag.view.json', import.meta.url), 'utf8'));
const KEX_CATALOG = 'https://github.com/devdownin/Kex-anHarness/a2ui/catalogs/kex/v1/catalog.json';
const surface = (surfaceId, override = {}) => ({
  tool: 'kex_consumer_lag', surfaceId,
  messages: [{ version: '1.0', createSurface: { surfaceId, catalogId: KEX_CATALOG, ...view, ...override } }],
});

const traceView = JSON.parse(await readFile(new URL('../resources/a2ui/kex_trace_key.view.json', import.meta.url), 'utf8'));
const BASIC_CATALOG = 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json';

/** Le pied que A2uiSurfaceComposer ajoute : l'heure du relevé, puis les boutons offerts. */
function withFooter(base, observedAt, actions) {
  const components = base.components.map((component) => (component.id === 'root'
    ? { ...component, children: [...component.children, 'footer'] } : component));
  components.push({ id: 'observed', component: 'Freshness', at: { '@path': '/observedAt' } });
  for (const [name, label] of actions) {
    components.push({ id: `action_${name}`, component: 'Button', '@catalogId': BASIC_CATALOG, child: `action_${name}_label`,
      variant: 'borderless', action: { event: { name, context: {} } } });
    components.push({ id: `action_${name}_label`, component: 'Text', '@catalogId': BASIC_CATALOG, text: label });
  }
  components.push({ id: 'footer', component: 'Row', '@catalogId': BASIC_CATALOG, align: 'center',
    children: ['observed', ...actions.map(([name]) => `action_${name}`)] });
  return { components, dataModel: { ...base.dataModel, observedAt } };
}

const traceSurface = (surfaceId, observedAt, actions = [['refresh', 'Relancer la trace'], ['resume', 'Poursuivre la trace']]) => ({
  tool: 'kex_trace_key', surfaceId,
  messages: [{ version: '1.0', createSurface: { surfaceId, catalogId: KEX_CATALOG, ...withFooter(traceView, observedAt, actions) } }],
});

const dlqView = JSON.parse(await readFile(new URL('../resources/a2ui/kex_dlq_diagnosis.view.json', import.meta.url), 'utf8'));
const dlqSurface = (surfaceId, dataModel = {}) => ({
  tool: 'kex_dlq_diagnosis', surfaceId,
  messages: [{ version: '1.0', createSurface: { surfaceId, catalogId: KEX_CATALOG,
    ...withFooter({ ...dlqView, dataModel: { ...dlqView.dataModel, ...dataModel } }, '2026-12-08T10:15:30Z', [['refresh', 'Rafraîchir']]) } }],
});

const sse = (events) => events.map(([name, data]) =>
  `event:${name}\ndata:${typeof data === 'string' ? data : JSON.stringify(data)}\n\n`).join('');

/** Un réglage du chat, rangé dans le menu « Options » : posé sans l'ouvrir. */
const setSwitch = (page, selector, on) => page.locator(selector).evaluate((input, wanted) => {
  if (input.checked !== wanted) input.click();
}, on);

const browser = await playwright.chromium.launch();
const failures = [];

async function check(name, run) {
  try {
    await Promise.race([run(), new Promise((_, reject) => setTimeout(() => reject(new Error('délai de 60 s dépassé')), 60000))]);
    console.log(`  ✓ ${name}`);
  } catch (error) {
    failures.push(name);
    console.log(`  ✗ ${name}\n      ${error.message.split('\n').slice(0, 6).join('\n      ')}`);
  }
}

async function chat(viewport, events, prepare) {
  const context = await browser.newContext({ viewport });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  const pageErrors = [];
  page.on('pageerror', (error) => pageErrors.push(error.message));
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/chat/stream', (route) => route.fulfill({
    status: 200, headers: { 'Content-Type': 'text/event-stream' }, body: sse(events),
  }));
  if (prepare) await prepare(page);
  await page.goto(`${BASE}/#/chat`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  await page.waitForSelector('#view-chat:not([hidden])');
  await setSwitch(page, '#stream-mode', true);
  await page.fill('#prompt', 'Pourquoi billing-consumer prend-il du retard ?');
  await page.click('#send');
  await page.waitForSelector('#transcript .turn.agent .bubble:not(.caret)');
  return { context, page, pageErrors };
}

/** Sous une même réponse, une seule vue s'ouvre d'elle-même : ce qui se mesure ensuite les veut toutes. */
const unfold = (page) => page.locator('.a2ui-fold').evaluateAll((folds) => folds.forEach((fold) => { fold.open = true; }));

const answer = 'Le groupe **billing-consumer** est à l’arrêt : 40 000 messages attendent et aucun membre n’est assigné.';
const streamed = [
  ['conversation', 'conv-a2ui'],
  ['tool-start', { tool: 'kex_consumer_lag' }],
  ['tool', { tool: 'kex_consumer_lag', durationMillis: 412, failed: false }],
  ['surface', surface('kex_vue1')],
  ['token', answer],
  ['done', 'response-complete'],
];

await check('la vue se dessine sous la réponse, le texte reste entier', async () => {
  const { context, page, pageErrors } = await chat({ width: 1440, height: 900 }, streamed);
  try {
    const turn = page.locator('#transcript .turn.agent').last();
    await turn.locator('.a2ui-surface').waitFor();
    assert.match(await turn.locator('.bubble').innerText(), /billing-consumer/);
    // La vue suit la bulle et précède les pastilles d'outils.
    const order = await turn.evaluate((node) => [...node.children].map((child) => child.className));
    assert.ok(order.indexOf('turn-surfaces') === order.findIndex((name) => name.includes('bubble')) + 1, order.join(' | '));

    const view = turn.locator('.a2ui-surface');
    assert.equal(await view.locator('[role="heading"]').innerText(), 'Retard des consommateurs');
    assert.match(await view.innerText(), /billing\.events/);
    assert.match(await view.locator('.a2ui-badge').first().innerText(), /BLOQUÉ/);
    assert.match(await view.innerText(), /3 groupes examinés sur 3 lisant ce topic \(12 dans le cluster\)/);
    assert.match(await view.locator('.a2ui-origin').innerText(), /aucune valeur n’y est écrite par le modèle/);
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
});

await check('une mesure absente se lit « non mesuré » avec sa raison, jamais 0', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed);
  try {
    const groups = page.locator('.a2ui-surface table').first();
    await groups.waitFor();
    const firstRow = groups.locator('tbody tr').first();
    const cells = await firstRow.locator('td').allInnerTexts();
    assert.equal(cells[0], 'billing-consumer', 'le groupe à l’arrêt vient en premier');
    assert.match(cells[4], /^40\s000$/);
    assert.equal(cells[5], 'non mesuré');
    assert.match(await firstRow.locator('td').nth(5).locator('.unmeasured').getAttribute('title'), /retention/);
    // Le groupe illisible : tout est « non mesuré », rien n'est zéro.
    const unknown = await groups.locator('tbody tr').nth(1).locator('td').allInnerTexts();
    assert.equal(unknown[0], 'billing-replay');
    assert.deepEqual([unknown[3], unknown[4], unknown[5]], ['non mesuré', 'non mesuré', 'non mesuré']);
    assert.match(unknown[7], /Lecture impossible : TimeoutException/);
  } finally { await context.close(); }
});

await check('la couverture partielle et l’avertissement accompagnent le tableau', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed);
  try {
    const coverage = page.locator('.a2ui-coverage');
    await coverage.waitFor();
    assert.match(await coverage.innerText(), /Relevé partiel/);
    assert.match(await coverage.innerText(), /could not be described in time/);
  } finally { await context.close(); }
});

await check('le tri garde les mesures absentes en bas, dans les deux sens', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed);
  try {
    const partitions = page.locator('.a2ui-card table');
    await partitions.waitFor();
    assert.match(await partitions.locator('caption').innerText(), /Partitions de billing-consumer/);
    const sortButton = partitions.locator('thead th').nth(3).locator('button.sort');
    const lagColumn = async () => (await partitions.locator('tbody tr td:nth-child(4)').allInnerTexts()).map((t) => t.replace(/\s/g, ''));
    await sortButton.click();
    assert.deepEqual(await lagColumn(), ['100', '39900', 'nonmesuré'], 'croissant');
    await sortButton.click();
    assert.deepEqual(await lagColumn(), ['39900', '100', 'nonmesuré'], 'décroissant');
  } finally { await context.close(); }
});

await check('la vue est rejouée depuis la transcription locale', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed);
  try {
    await page.locator('.a2ui-surface').waitFor();
    // La reprise passe par l'historique : seule la transcription du navigateur la porte.
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
    await page.click('#open-history');
    await page.click('#drawer-body .card button.primary');
    await page.locator('#transcript .a2ui-surface').waitFor();
    assert.match(await page.locator('#transcript .a2ui-surface').innerText(), /billing-consumer/);
  } finally { await context.close(); }
});

await check('une vue hors catalogue n’est pas dessinée et le dit', async () => {
  const hostile = surface('kex_vue2', { components: [
    { id: 'root', component: 'Column', '@catalogId': BASIC_CATALOG, children: ['x', 'y', 'z', 'w'] },
    { id: 'x', component: 'Button', '@catalogId': BASIC_CATALOG, child: 'y',
      action: { functionCall: { '@call': 'openUrl', args: { url: 'https://example.invalid' } } } },
    { id: 'y', component: 'Title', text: '<img src=x onerror=alert(1)>' },
    { id: 'z', component: 'Button', '@catalogId': BASIC_CATALOG, child: 'y', action: { event: { name: 'delete_topic' } } },
    { id: 'w', component: 'TextField', '@catalogId': BASIC_CATALOG, label: 'Topic à supprimer' },
  ] });
  const { context, page, pageErrors } = await chat({ width: 1440, height: 900 },
    [['conversation', 'conv-a2ui-2'], ['surface', hostile], ['token', 'Réponse.'], ['done', 'response-complete']]);
  try {
    const turn = page.locator('#transcript .turn.agent').last();
    await turn.locator('.a2ui-surface').waitFor();
    assert.equal(await turn.locator('.a2ui-surface button').count(), 0, 'ni fonction, ni événement hors liste blanche');
    assert.equal(await turn.locator('.a2ui-surface input').count(), 0, 'aucune saisie');
    assert.equal(await turn.locator('.a2ui-surface img').count(), 0, 'le texte n’est jamais du HTML');
    assert.match(await turn.locator('[role="heading"]').innerText(), /<img src=x/);
    assert.match(await turn.locator('.turn-surfaces').innerText(), /Vue partielle : 3 élément\(s\) non affiché\(s\) — Action non prise en charge : x/);
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
});

const traced = [
  ['conversation', 'conv-a2ui-trace'],
  ['tool-start', { tool: 'kex_trace_key' }],
  ['tool', { tool: 'kex_trace_key', durationMillis: 10012, failed: false }],
  ['surface', traceSurface('kex_trace1', '2026-12-08T10:15:30Z')],
  ['token', 'ORD-1042 a atteint orders.shipped ; le paiement a pris le plus de temps.'],
  ['done', 'response-complete'],
];

await check('la trace se lit en chronologie, sans latence inventée', async () => {
  const { context, page, pageErrors } = await chat({ width: 1440, height: 900 }, traced);
  try {
    const view = page.locator('#transcript .a2ui-surface').last();
    await view.waitFor();
    assert.equal(await view.locator('[role="heading"]').innerText(), "Trace d'une clé");
    assert.match(await view.innerText(), /EXACT_KEY = ORD-1042/);
    assert.match(await view.innerText(), /3 sauts · le plus lent : payments\.authorized/);
    const hops = view.locator('.a2ui-hop');
    assert.equal(await hops.count(), 3);
    // Premier saut : aucune ligne de latence, ni « 0 », ni « non mesuré ».
    assert.equal(await hops.nth(0).locator('.a2ui-hop-latency').count(), 0);
    assert.match(await hops.nth(1).locator('.a2ui-hop-latency').innerText(), /^\+4 s depuis le saut précédent$/);
    assert.match(await hops.nth(1).getAttribute('class'), /slowest/);
    assert.match(await hops.nth(1).locator('.a2ui-badge').innerText(), /le plus lent/);
    assert.match(await hops.nth(2).locator('.a2ui-hop-latency').innerText(), /Latence non mesurée : .*horloges/);
    assert.match(await hops.nth(2).innerText(), /au moins 50 occurrences \(plafond atteint\)/);
    assert.match(await hops.nth(2).innerText(), /partition 0 · offset 5\s021/);
    assert.match(await view.innerText(), /Horloges en désaccord : orders\.shipped/);
    assert.match(await view.locator('.a2ui-coverage').innerText(), /orders\.archive|partiel/i);
    // L'extrait du message est du texte : la balise qu'il contient ne s'exécute pas.
    assert.match(await hops.nth(2).locator('.a2ui-hop-preview').innerText(), /<script>alert\(1\)<\/script>/);
    assert.equal(await view.locator('script').count(), 0);
    assert.match(await view.locator('.a2ui-freshness').innerText(), /^Relevé à \d{2}:\d{2}:30$/);
    assert.deepEqual(await view.locator('.a2ui-action').allInnerTexts(), ['Relancer la trace', 'Poursuivre la trace']);
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
});

await check('un bouton relance l’appel retenu, remplace la vue et la transcription', async () => {
  const sent = [];
  let release;
  const answered = new Promise((resolve) => { release = resolve; });
  const prepare = (page) => page.route('**/api/agent/ui/actions', async (route) => {
    sent.push(JSON.parse(route.request().postData()));
    await answered;
    await route.fulfill({ status: 200, contentType: 'application/json',
      body: JSON.stringify(traceSurface('kex_trace2', '2026-12-08T10:20:45Z', [['refresh', 'Relancer la trace']])) });
  });
  const { context, page, pageErrors } = await chat({ width: 1440, height: 900 }, traced, prepare);
  try {
    const turn = page.locator('#transcript .turn.agent').last();
    await turn.locator('.a2ui-action').first().waitFor();
    await turn.locator('.a2ui-action', { hasText: 'Relancer la trace' }).click();
    // Pendant l'appel, aucun des deux boutons ne repart.
    await page.waitForFunction(() => [...document.querySelectorAll('.a2ui-action')].every((b) => b.disabled));
    assert.equal(await turn.locator('.a2ui-action[aria-busy="true"]').count(), 1);
    release();
    await turn.locator('.a2ui-surface[data-surface-id="kex_trace2"]').waitFor();
    assert.equal(await turn.locator('.a2ui-surface').count(), 1, 'la vue rafraîchie prend la place de l’ancienne');
    assert.match(await turn.locator('.a2ui-freshness').innerText(), /:45$/);
    assert.equal(sent.length, 1);
    assert.equal(sent[0].version, '1.0');
    assert.deepEqual({ ...sent[0].action, timestamp: undefined }, { name: 'refresh', surfaceId: 'kex_trace1',
      sourceComponentId: 'action_refresh', timestamp: undefined, context: {} }, 'ni outil ni arguments envoyés');

    // Rejouée depuis l'historique, la conversation montre la vue rafraîchie.
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
    await page.click('#open-history');
    await page.click('#drawer-body .card button.primary');
    await page.locator('#transcript .a2ui-surface').waitFor();
    assert.equal(await page.locator('#transcript .a2ui-surface').getAttribute('data-surface-id'), 'kex_trace2');
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
});

await check('une vue expirée le dit et garde ses boutons', async () => {
  const prepare = (page) => page.route('**/api/agent/ui/actions', (route) => route.fulfill({
    status: 410, contentType: 'application/problem+json',
    body: JSON.stringify({ status: 410, detail: 'Vue expirée ou action non proposée : reposez la question pour une vue neuve.' }),
  }));
  const { context, page } = await chat({ width: 1440, height: 900 }, traced, prepare);
  try {
    const turn = page.locator('#transcript .turn.agent').last();
    await turn.locator('.a2ui-action', { hasText: 'Poursuivre la trace' }).click();
    await turn.locator('.a2ui-action-error').waitFor();
    assert.match(await turn.locator('.a2ui-action-error').innerText(), /^Action impossible : Vue expirée/);
    assert.equal(await turn.locator('.a2ui-surface[data-surface-id="kex_trace1"]').count(), 1, 'la vue reste');
    await page.waitForFunction(() => [...document.querySelectorAll('.a2ui-action')].every((b) => !b.disabled));
    // Un second refus ne s'empile pas sous le premier.
    await turn.locator('.a2ui-action', { hasText: 'Poursuivre la trace' }).click();
    await page.waitForFunction(() => document.querySelectorAll('.a2ui-action-error').length === 1
      && [...document.querySelectorAll('.a2ui-action')].every((b) => !b.disabled));
    if (SHOTS) await turn.screenshot({ path: `${SHOTS}/a2ui-trace.png` });
  } finally { await context.close(); }
});

await check('sans le flux, la réponse bloquante porte aussi ses vues et les rejoue', async () => {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  try {
    await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
    await page.route('**/api/agent/chat', (route) => route.fulfill({ status: 200, contentType: 'application/json',
      body: JSON.stringify({ conversationId: 'conv-a2ui-bloquant', content: 'Réponse sans flux.', tools: [],
        sources: [], surfaces: [traceSurface('kex_trace_bloquant', '2026-12-08T10:15:30Z')] }) }));
    await page.goto(`${BASE}/#/chat`, { waitUntil: 'domcontentloaded' });
    await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
    await page.waitForSelector('#view-chat:not([hidden])');
    await setSwitch(page, '#stream-mode', false);
    await page.fill('#prompt', 'Où est ORD-1042 ?');
    await page.click('#send');
    await page.locator('#transcript .a2ui-surface[data-surface-id="kex_trace_bloquant"]').waitFor();
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
    await page.click('#open-history');
    await page.click('#drawer-body .card button.primary');
    await page.locator('#transcript .a2ui-surface[data-surface-id="kex_trace_bloquant"]').waitFor();
  } finally { await context.close(); }
});

await check('la file de rejets : part mesurée, tendance de l’outil, tableaux dits de l’échantillon', async () => {
  const events = [
    ['conversation', 'conv-dlq'],
    ['tool', { tool: 'kex_dlq_diagnosis', durationMillis: 412, failed: false }],
    ['surface', dlqSurface('kex_dlq1')],
    ['token', 'La file orders.payment.dlq grossit : 2,5 % du trafic source y tombe.'],
    ['done', 'response-complete'],
  ];
  const { context, page, pageErrors } = await chat({ width: 1440, height: 900 }, events);
  try {
    const view = page.locator('#transcript .a2ui-surface').last();
    await view.waitFor();
    assert.equal(await view.locator('[role="heading"]').innerText(), 'File de rejets');
    assert.match(await view.locator('.state-tag').first().innerText(), /INCREASING/);
    assert.match(await view.innerText(), /2,5 %/);
    assert.match(await view.innerText(), /Échantillon : 20 messages récents, plafond de lecture atteint/);
    assert.deepEqual((await view.locator('.a2ui-caption').allInnerTexts()).map((t) => t.trim()).slice(0, 3),
      ['Signatures d\'erreur (échantillon)', 'Clés répétées (échantillon)', 'Partitions touchées (échantillon)']);
    // La dernière arrivée est un instant lisible, pas un nombre de millisecondes.
    assert.doesNotMatch(await view.innerText(), /1765188897000/);
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
  // Sans source, la part n'est pas mesurable : la vue le dit et n'affiche jamais 0 %.
  const unmeasured = events.map(([name, data]) => (name === 'surface' ? [name, dlqSurface('kex_dlq0', {
    share: { measured: false, reason: 'a complete aligned DLQ and source window is required' },
    source: 'Source non fournie : la part des échecs n\'est pas mesurable.' })] : [name, data]));
  const second = await chat({ width: 1440, height: 900 }, unmeasured);
  try {
    const view = second.page.locator('#transcript .a2ui-surface').last();
    await view.waitFor();
    assert.match(await view.innerText(), /non mesuré/);
    assert.match(await view.innerText(), /aligned DLQ and source window/);
    assert.doesNotMatch(await view.innerText(), /\b0 %/);
  } finally { await second.context.close(); }
});

await check('le chat contextuel dessine les vues et les rejoue à la réouverture', async () => {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  const pageErrors = [];
  page.on('pageerror', (error) => pageErrors.push(error.message));
  try {
    await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
    await page.route('**/api/agent/chat/stream', (route) => route.fulfill({ status: 200,
      headers: { 'Content-Type': 'text/event-stream' }, body: sse([['conversation', 'conv-a2ui-contexte'],
        ['surface', dlqSurface('kex_dlq_ctx')], ['token', 'Réponse contextuelle.'], ['done', '']]) }));
    await page.goto(`${BASE}/#/chat`, { waitUntil: 'domcontentloaded' });
    await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
    const open = () => page.evaluate(() => dispatchEvent(new CustomEvent('kex:context-chat', { detail: {
      contextId: 'dlq:orders.payment.dlq', title: 'File orders.payment.dlq', context: 'DLQ orders.payment.dlq' } })));
    await open();
    await page.waitForSelector('#context-chat:not([hidden])');
    await page.fill('#context-chat-prompt', 'Pourquoi cette file grossit ?');
    await page.click('#context-chat-send');
    await page.locator('#context-chat-transcript .a2ui-surface[data-surface-id="kex_dlq_ctx"]').waitFor();
    assert.match(await page.locator('#context-chat-transcript').innerText(), /Réponse contextuelle\./);
    await page.click('#context-chat-close');
    await open();
    await page.locator('#context-chat-transcript .a2ui-surface[data-surface-id="kex_dlq_ctx"]').waitFor();
    assert.equal(await page.locator('#context-chat-transcript .a2ui-surface').count(), 1);
    const overflow = await page.locator('#context-chat-transcript').evaluate((node) => node.scrollWidth - node.clientWidth);
    assert.ok(overflow <= 1, `le panneau déborde de ${overflow} px`);
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
});

await check('les décisions en attente : affirmations marquées, un lien vers la console et aucun bouton d’écriture', async () => {
  const decisionView = JSON.parse(await readFile(new URL('../resources/a2ui/pending_decisions.view.json', import.meta.url), 'utf8'));
  const decisions = { tool: 'pending_decisions', surfaceId: 'kex_decisions1',
    messages: [{ version: '1.0', createSurface: { surfaceId: 'kex_decisions1', catalogId: KEX_CATALOG,
      ...withFooter(decisionView, '2026-12-08T10:15:30Z', []) } }] };
  const posted = [];
  const prepare = (page) => page.route('**/api/agent/ui/actions', (route) => { posted.push(route.request().url()); return route.abort(); });
  const { context, page, pageErrors } = await chat({ width: 1440, height: 900 }, [
    ['conversation', 'conv-decisions'],
    ['tool', { tool: 'pending_decisions', durationMillis: 4, failed: false }],
    ['surface', decisions],
    ['token', 'Deux décisions attendent votre validation.'],
    ['done', 'response-complete'],
  ], prepare);
  try {
    const view = page.locator('#transcript .a2ui-surface').last();
    await view.waitFor();
    assert.equal(await view.locator('.a2ui-card').count(), 3);
    // L'appel exact, pas seulement ce que le modèle a proposé : origine et commit non figé.
    assert.match(await view.innerText(), /fixé par la liaison/);
    assert.match(await view.innerText(), /non figé : l’état du dépôt|non figé : l'état du dépôt/);
    assert.match(await view.innerText(), /affirmation, aucun outil cité/);
    assert.match(await view.innerText(), /72 %/);
    assert.match(await view.innerText(), /Aucune simulation prévue pour cette action\./);
    // Aucun bouton : ni Approuver, ni Refuser, ni rien qui parte au serveur.
    assert.equal(await view.locator('button.a2ui-action').count(), 0);
    const links = view.locator('a.a2ui-link');
    assert.deepEqual(await links.evaluateAll((nodes) => nodes.map((node) => node.getAttribute('href'))),
      ['/#/decisions?decision=dec-7f3a', '/#/decisions?decision=dec-9b21', '/#/decisions?decision=dec-c410']);
    await links.first().click();
    await page.waitForFunction(() => location.hash.startsWith('#/decisions?decision=dec-7f3a'));
    assert.deepEqual(posted, [], 'le lien n’envoie aucune action');
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
});

await check('les vues Argos Architect : non vérifiable à part, couverture non mesurée, livrables dans un nouvel onglet', async () => {
  const tools = ['validate_audit_results', 'compare_audits', 'generate_audit_report', 'bootstrap_audit', 'dependency_graph',
    'analyze_debt_hotspots', 'architecture_map', 'export_review_sheet', 'kafka_flow_graph', 'run_pre_audit', 'get_audit_summary', 'get_review_queue',
    'generate_dex', 'generate_daa', 'generate_dat', 'build_project_dossier', 'system_landscape', 'kafka_landscape', 'validate_dossier_consistency'];
  const nth = (tool) => tools.indexOf(tool);
  const events = [['conversation', 'conv-myarchitec']];
  for (const [index, tool] of tools.entries()) {
    const audit = JSON.parse(await readFile(new URL(`../resources/a2ui/myarchitec/${tool}.view.json`, import.meta.url), 'utf8'));
    const surfaceId = `kex_audit${index}`;
    events.push(['tool', { tool, durationMillis: 12, failed: false }], ['surface', { tool, surfaceId,
      messages: [{ version: '1.0', createSurface: { surfaceId, catalogId: KEX_CATALOG, ...withFooter(audit, '2026-12-08T10:15:30Z', []) } }] }]);
  }
  events.push(['token', 'Audit terminé.'], ['done', 'response-complete']);
  for (const viewport of [{ width: 1440, height: 900 }, { width: 390, height: 844 }]) {
    const { context, page, pageErrors } = await chat(viewport, events);
    try {
      const views = page.locator('#transcript .a2ui-surface');
      await views.nth(tools.length - 1).waitFor();
      assert.equal(await views.count(), tools.length, 'une vue par outil, aucune refusée');
      await page.locator('.turn-copy').waitFor();
      await unfold(page);
      const synthesis = await views.nth(0).innerText();
      assert.match(synthesis, /Maturité \(indicative\)/i);
      assert.match(synthesis, /Non vérifiable : rien n'a permis de trancher/);
      assert.match(synthesis, /score de maturité non significatif/);
      assert.match(await views.nth(1).innerText(), /F-AUTO-009/);
      const portal = views.nth(2).locator('a.a2ui-external').first();
      assert.equal(await portal.getAttribute('href'), 'http://localhost:8090/reports/audit-dashboard.html');
      assert.equal(await portal.getAttribute('target'), '_blank');
      assert.equal(await portal.getAttribute('rel'), 'noopener noreferrer');
      // La couverture absente se lit « non mesuré » avec sa raison, jamais 0 %.
      const hotspots = await views.nth(5).innerText();
      assert.match(hotspots, /aucun rapport de couverture \(JaCoCo, Cobertura\) trouvé dans le dépôt/);
      assert.doesNotMatch(hotspots, /\b0 %/);
      assert.match(await views.nth(6).innerText(), /Service\/application web en couches/);
      // Un score non significatif ne montre pas son chiffre ; une page de file se dit page.
      const status = await views.nth(nth('get_audit_summary')).innerText();
      assert.match(status, /Score non significatif \(couverture 23 %\)/);
      assert.doesNotMatch(status, /61[.,]8/);
      assert.match(await views.nth(nth('get_review_queue')).innerText(), /6 élément\(s\) affiché\(s\) sur 40/);
      assert.match(await views.nth(nth('kafka_landscape')).innerText(), /Relevé partiel dans : orders/);
      assert.match(await views.nth(nth('validate_dossier_consistency')).innerText(), /non fait/);
      // La fiche de revue : un lien, aucun bouton qui tranche un constat.
      const review = views.nth(7);
      assert.equal(await review.locator('a.a2ui-external').getAttribute('href'), 'http://localhost:8090/reports/human-review.yml');
      assert.equal(await review.locator('button.a2ui-action').count(), 0);
      // Les flux Kafka : un service sans indice n'est pas « sans base », et le relevé partiel se dit.
      const kafka = await views.nth(8).innerText();
      assert.match(kafka, /JDBC \(pilote PostgreSQL\)/);
      assert.match(kafka, /relevé partiel/i);
      assert.match(kafka, /internal\.audit\.history/);
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
      assert.ok(overflow <= 1, `${viewport.width} px : la page déborde de ${overflow} px`);
      assert.deepEqual(pageErrors, []);
      if (SHOTS) await views.nth(0).screenshot({ path: `${SHOTS}/a2ui-myarchitec-${viewport.width}.png` });
    } finally { await context.close(); }
  }
});

await check('la topologie déclarée contre l’observée : « non retrouvé », jamais « absent », et ce qui n’a pas été lu', async () => {
  const view = JSON.parse(await readFile(new URL('../resources/a2ui/kafka_topology_crosscheck.view.json', import.meta.url), 'utf8'));
  const tool = 'kafka_topology_crosscheck';
  const events = [['conversation', 'conv-topology'], ['tool', { tool, durationMillis: 40, failed: false }],
    ['surface', { tool, surfaceId: 'kex_topology1', messages: [{ version: '1.0', createSurface: { surfaceId: 'kex_topology1',
      catalogId: KEX_CATALOG, ...withFooter(view, '2026-12-08T10:15:30Z', []) } }] }],
    ['token', 'Croisement terminé.'], ['done', 'response-complete']];
  for (const viewport of [{ width: 1440, height: 900 }, { width: 390, height: 844 }]) {
    const { context, page, pageErrors } = await chat(viewport, events);
    try {
      const surface = page.locator('#transcript .a2ui-surface').last();
      await surface.waitFor();
      const text = await surface.innerText();
      assert.match(text, /Un relevé partiel ne prouve pas une absence\./);
      assert.match(text, /non retrouvés dans le code lu/i);
      assert.match(text, /nom paramétré « \$\{shop\.audit-topic\} »/);
      assert.doesNotMatch(text, /\babsents?\b|inutilisés?/i);
      // Par service : le groupe du code face au cluster, et le groupe vu que le code ne déclare pas.
      assert.match(text, /Flux du code face au cluster, par service/);
      assert.match(text, /aucun groupe déclaré ne lit ce topic dans le cluster/);
      assert.match(text, /legacy-reporting/);
      assert.match(text, /\(relevé du code partiel\)/);
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
      assert.ok(overflow <= 1, `${viewport.width} px : la page déborde de ${overflow} px`);
      assert.deepEqual(pageErrors, []);
      if (SHOTS) await surface.screenshot({ path: `${SHOTS}/a2ui-topology-${viewport.width}.png` });
    } finally { await context.close(); }
  }
});

await check('sur téléphone, le tableau et la trace défilent au lieu d’élargir la page', async () => {
  for (const [events, name] of [[streamed, 'a2ui-phone'], [traced, 'a2ui-trace-phone']]) {
    const { context, page } = await chat({ width: 390, height: 844 }, events);
    try {
      await page.locator('.a2ui-surface').waitFor();
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
      assert.ok(overflow <= 1, `${name} : la page déborde de ${overflow} px`);
      if (SHOTS) await page.locator('#transcript .turn.agent').last().screenshot({ path: `${SHOTS}/${name}.png` });
    } finally { await context.close(); }
  }
});

if (SHOTS) {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed);
  await page.locator('.a2ui-surface').waitFor();
  await page.locator('#transcript .turn.agent').last().screenshot({ path: `${SHOTS}/a2ui-desktop.png` });
  await context.close();
}

// ── Vues d'Explorer et d'Argos RAG : courbes, tableaux, liens ──

const EXPLORER_VIEWS = ['kex_topic_activity', 'kex_forecast_metric', 'kex_metric_history', 'kex_cluster_health',
  'kex_diagnose_consumer', 'kex_process_health', 'kex_sql_query', 'kex_consumer_lag_trend', 'kex_catch_up_estimate', 'kex_consumer_progress',
  'kex_pending_business_keys', 'kex_recent_changes', 'kex_deployment_events',
  'kex_compare_windows', 'kex_list_predicted_threshold_breaches', 'kex_incident_evidence', 'spectra_search'];
const explorerSurfaces = await Promise.all(EXPLORER_VIEWS.map(async (tool) => {
  const frozen = JSON.parse(await readFile(new URL(`../resources/a2ui/${tool}.view.json`, import.meta.url), 'utf8'));
  return { tool, surfaceId: `kex_${tool}`, messages: [{ version: '1.0',
    createSurface: { surfaceId: `kex_${tool}`, catalogId: KEX_CATALOG, ...frozen } }] };
}));
const explorerStream = [['conversation', 'conv-explorer'], ...explorerSurfaces.map((view) => ['surface', view]),
  ['token', 'Voici le relevé.'], ['done', 'response-complete']];
const viewOf = (page, tool) => page.locator(`.a2ui-surface[data-surface-id="kex_${tool}"]`);

for (const [label, viewport] of [['bureau', { width: 1440, height: 900 }], ['téléphone', { width: 390, height: 844 }]]) {
  await check(`les dix-sept vues d’Explorer et de RAG se dessinent entières (${label})`, async () => {
    const { context, page, pageErrors } = await chat(viewport, explorerStream);
    try {
      await viewOf(page, 'spectra_search').waitFor();
      await page.waitForFunction(() => !document.querySelector('.bubble.caret'));
      await unfold(page);
      assert.equal(await page.locator('.a2ui-surface').count(), EXPLORER_VIEWS.length);
      assert.doesNotMatch(await page.locator('#transcript').innerText(), /Vue partielle|illisible/);
      const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
      assert.ok(overflow <= 0, `la page déborde de ${overflow} px`);
      // Un identifiant sans espace dans le bandeau sortait de la vue sans élargir la page.
      const spilled = await page.locator('.a2ui-coverage').evaluateAll((banners) => banners.filter((banner) => {
        const surface = banner.closest('.a2ui-surface');
        return banner.getBoundingClientRect().right > surface.getBoundingClientRect().right + 1
          || surface.scrollWidth > surface.clientWidth + 1;
      }).map((banner) => banner.textContent.slice(0, 80)));
      assert.deepEqual(spilled, []);
      if (SHOTS) for (const tool of EXPLORER_VIEWS) await viewOf(page, tool).screenshot({ path: `${SHOTS}/${label}-${tool}.png` });
      assert.deepEqual(pageErrors, []);
    } finally { await context.close(); }
  });
}

await check('une courbe interrompt ses absences et donne ses valeurs en tableau', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, explorerStream);
  try {
    await page.locator('.turn-copy').waitFor();
    await unfold(page);
    const history = viewOf(page, 'kex_metric_history');
    await history.locator('svg').waitFor();
    const path = await history.locator('path.a2ui-line').getAttribute('d');
    assert.equal((path.match(/M/g) || []).length, 2, 'la valeur absente coupe la courbe en deux');
    assert.match(await history.locator('svg').getAttribute('aria-label'), /dernière valeur .* minimum .* maximum/);
    await history.locator('.a2ui-values summary').click();
    assert.equal(await history.locator('.a2ui-values tbody tr').count(), 24);
    assert.equal(await history.locator('.a2ui-values td.unmeasured').innerText(), 'non mesuré');

    const forecast = viewOf(page, 'kex_forecast_metric');
    assert.equal(await forecast.locator('path.a2ui-line.projected').count(), 1);
    assert.equal(await forecast.locator('polygon.a2ui-band').count(), 1);
    assert.match(await forecast.innerText(), /Mode observation/);

    // Un topic sans message : une mesure à zéro, donc un axe et aucune barre, pas « non mesuré ».
    const silent = viewOf(page, 'kex_topic_activity').locator('.a2ui-chart').nth(2);
    assert.equal(await silent.locator('rect.a2ui-bar').count(), 0);
    assert.match(await silent.innerText(), /maximum 0 messages/);
  } finally { await context.close(); }
});

await check('les liens d’une vue s’ouvrent à part, et seulement en http', async () => {
  const link = (href) => ({ tool: 'kex_cluster_health', surfaceId: `kex_${href.length}`, messages: [{ version: '1.0',
    createSurface: { surfaceId: `kex_${href.length}`, catalogId: KEX_CATALOG, dataModel: {},
      components: [{ id: 'root', component: 'Column', '@catalogId': BASIC_CATALOG, children: ['title', 'explorer'] },
        { id: 'title', component: 'Title', text: 'Vue' },
        { id: 'explorer', component: 'ExternalLink', text: 'Ouvrir dans Explorer', href }] } }] });
  const { context, page } = await chat({ width: 1440, height: 900 }, [['conversation', 'conv-liens'],
    ['surface', link('https://explorer.example/cluster')], ['surface', link('javascript:alert(1)')],
    ['surface', explorerSurfaces.at(-1)], ['token', 'Réponse.'], ['done', 'response-complete']]);
  try {
    await viewOf(page, 'spectra_search').waitFor();
    const opened = page.locator('a.a2ui-external', { hasText: 'Ouvrir dans Explorer' });
    assert.equal(await opened.count(), 1);
    assert.equal(await opened.getAttribute('target'), '_blank');
    assert.equal(await opened.getAttribute('rel'), 'noopener noreferrer');
    const sources = viewOf(page, 'spectra_search').locator('a.a2ui-external');
    assert.equal(await sources.count(), 1, 'un document sans adresse reste du texte');
    assert.equal(await sources.getAttribute('href'), 'https://docs.example/runbook-facturation');
  } finally { await context.close(); }
});

await check('l’avancement d’un outil long se lit pendant qu’il tourne', async () => {
  // Un flux qui s'arrête sur l'étape : la pastille garde ce que le serveur a annoncé en dernier.
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed, async (target) => {
    await target.addInitScript(() => {
      const original = window.fetch;
      window.fetch = (input, init) => {
        if (!String(input?.url ?? input).includes('/chat/stream')) return original(input, init);
        const body = new ReadableStream({ start(controller) {
          const send = (name, data) => controller.enqueue(new TextEncoder().encode(`event:${name}\ndata:${data}\n\n`));
          send('conversation', 'conv-long');
          send('tool-start', '{"tool":"run_pre_audit"}');
          send('tool-progress', '{"tool":"run_pre_audit","progress":3,"total":12,"message":"Analyse des dépendances"}');
          window.finishTool = () => {
            send('tool', '{"tool":"run_pre_audit","durationMillis":900,"failed":false}');
            send('token', 'Terminé.');
            send('done', 'response-complete');
            controller.close();
          };
        } });
        return Promise.resolve(new Response(body, { status: 200, headers: { 'Content-Type': 'text/event-stream' } }));
      };
      const wait = setInterval(() => {
        const chip = document.querySelector('.chip.running');
        if (!chip) return;
        clearInterval(wait);
        window.runningChip = chip.textContent;
        setTimeout(() => { window.runningChip = chip.textContent; window.finishTool(); }, 200);
      }, 20);
    });
  });
  try {
    await page.locator('.chip:not(.running)', { hasText: 'Pré-audit d’architecture' }).waitFor();
    assert.match(await page.evaluate(() => window.runningChip), /Pré-audit d’architecture3 sur 12 · Analyse des dépendances/);
    assert.equal(await page.locator('.chip.running').count(), 0);
  } finally { await context.close(); }
});

// ── La conversation elle-même : où regarde la page, repartir de zéro, vues repliées ──

/** Chaque échange répond par quarante lignes : bien plus qu'un écran, au bureau comme au téléphone. */
async function longChat(viewport) {
  let sent = 0;
  const opened = await chat(viewport, [], (page) => page.route('**/api/agent/chat/stream', (route) => {
    sent++;
    return route.fulfill({ status: 200, headers: { 'Content-Type': 'text/event-stream' }, body: sse([
      ['conversation', 'conv-longue'],
      ...Array.from({ length: 40 }, (_, line) => ['token', `Échange ${sent}, ligne ${line}.\ndata:\ndata:`]),
      ['done', 'response-complete']]) });
  }));
  const ask = async (question) => {
    const before = await opened.page.locator('#transcript .turn-copy').count();
    await opened.page.fill('#prompt', question);
    await opened.page.click('#send');
    await opened.page.waitForFunction((count) => document.querySelectorAll('#transcript .turn-copy').length > count, before);
  };
  return { ...opened, ask };
}

for (const [label, viewport] of [['bureau', { width: 1440, height: 900 }], ['téléphone', { width: 390, height: 844 }]]) {
  await check(`la question suivante monte en haut, avec le début de sa réponse (${label})`, async () => {
    const { context, page, ask } = await longChat(viewport);
    try {
      await ask('Et maintenant ?');
      const seen = await page.evaluate(() => {
        const last = (role) => [...document.querySelectorAll(`#transcript .turn.${role}`)].at(-1).getBoundingClientRect();
        const saisie = document.querySelector('#composer').getBoundingClientRect().top;
        const main = document.querySelector('main').getBoundingClientRect().top;
        return { question: last('user').top - main, room: saisie - last('agent').top };
      });
      assert.ok(seen.question >= 0 && seen.question < 60, `la question est à ${seen.question} px du haut`);
      assert.ok(seen.room > 150, `il ne reste que ${seen.room} px à la réponse`);
      assert.equal(await page.locator('#latest-answer').isVisible(), false);

      // Remonté lire le premier échange : le bouton paraît, et ramène au dernier.
      await page.locator('#transcript .turn').first().evaluate((turn) => turn.scrollIntoView());
      await page.locator('#latest-answer').click();
      await page.waitForFunction(() => document.querySelector('#latest-answer').hidden);
      const top = await page.evaluate(() => document.querySelector('#transcript').lastElementChild.getBoundingClientRect().top
        - document.querySelector('main').getBoundingClientRect().top);
      assert.ok(top >= 0 && top < 60, `la dernière réponse est à ${top} px du haut`);
    } finally { await context.close(); }
  });
}

await check('remonter pendant la réponse n’est pas annulé par la suite du flux', async () => {
  const { context, page, ask } = await longChat({ width: 1440, height: 900 });
  try {
    await ask('Deuxième');
    await page.evaluate(() => {
      const original = window.fetch;
      window.fetch = (input, init) => {
        if (!String(input?.url ?? input).includes('/chat/stream')) return original(input, init);
        const body = new ReadableStream({ start(controller) {
          window.send = (name, data) => controller.enqueue(new TextEncoder().encode(`event:${name}\ndata:${data}\n\n`));
          window.finish = () => { window.send('done', 'response-complete'); controller.close(); };
          window.send('conversation', 'conv-longue');
          window.send('token', 'Début.');
        } });
        return Promise.resolve(new Response(body, { status: 200, headers: { 'Content-Type': 'text/event-stream' } }));
      };
    });
    await page.fill('#prompt', 'Troisième');
    await page.click('#send');
    await page.locator('#transcript .turn.agent', { hasText: 'Début.' }).waitFor();
    await page.evaluate(() => { document.querySelector('main').scrollTop = 100; });
    await page.evaluate(() => { window.send('token', 'Suite.'); window.finish(); });
    await page.locator('#transcript .turn.agent', { hasText: 'Début.Suite.' }).locator('.turn-copy').waitFor();
    assert.equal(await page.evaluate(() => document.querySelector('main').scrollTop), 100);
  } finally { await context.close(); }
});

await check('« Nouvelle conversation » ne supprime rien, « Purger » demande d’abord', async () => {
  const deleted = [];
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed, (target) =>
    target.route('**/api/agent/conversations/**', (route) => { deleted.push(route.request().url()); return route.fulfill({ status: 204 }); }));
  try {
    await page.locator('.turn-copy').waitFor();
    await page.click('#new-conversation');
    assert.equal(await page.locator('#transcript .turn').count(), 0);
    assert.equal(await page.locator('#conversation-id').isVisible(), false);
    assert.deepEqual(deleted, []);
    // L'échange quitté se reprend.
    await page.click('#open-history');
    await page.locator('#drawer').getByRole('button', { name: /^Reprendre/ }).first().click();
    await page.locator('#transcript .a2ui-surface').waitFor();

    await page.click('#clear-conversation');
    await page.locator('#confirm').getByRole('button', { name: 'Annuler' }).click();
    assert.equal(await page.locator('#transcript .turn').count(), 2);
    assert.deepEqual(deleted, []);
    await page.click('#clear-conversation');
    await page.click('#confirm-accept');
    await page.waitForFunction(() => !document.querySelector('#transcript .turn'));
    assert.equal(deleted.length, 1);
  } finally { await context.close(); }
});

await check('une conversation purgée pendant sa réponse ne revient pas dans le navigateur', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed, (target) =>
    target.route('**/api/agent/conversations/**', (route) => route.fulfill({ status: 204 })));
  try {
    await page.locator('.turn-copy').waitFor();
    await page.evaluate(() => {
      const original = window.fetch;
      window.fetch = (input, init) => {
        if (!String(input?.url ?? input).includes('/chat/stream')) return original(input, init);
        const body = new ReadableStream({ start(controller) {
          controller.enqueue(new TextEncoder().encode('event:conversation\ndata:conv-a2ui\n\nevent:token\ndata:À effacer.\n\n'));
          init.signal.addEventListener('abort', () => {
            controller.error(new DOMException('arrêt', 'AbortError'));
            setTimeout(() => { window.aborted = true; }, 50);
          });
        } });
        return Promise.resolve(new Response(body, { status: 200, headers: { 'Content-Type': 'text/event-stream' } }));
      };
    });
    await page.fill('#prompt', 'Question à effacer');
    await page.click('#send');
    await page.locator('#transcript .turn.agent', { hasText: 'À effacer.' }).waitFor();
    await page.click('#clear-conversation');
    await page.click('#confirm-accept');
    await page.waitForFunction(() => window.aborted);
    assert.equal(await page.evaluate(() => Object.values(localStorage).some((saved) => saved.includes('effacer'))), false);
    assert.equal(await page.locator('#transcript .turn').count(), 0);
  } finally { await context.close(); }
});

await check('quitter une conversation pendant la réponse ne salit pas la suivante', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed);
  try {
    await page.route('**/api/agent/chat', async (route) => {
      await new Promise((done) => setTimeout(done, 400));
      await route.fulfill({ json: { conversationId: 'conv-quittee', content: 'Réponse tardive.', tools: [] } });
    });
    await setSwitch(page, '#stream-mode', false);
    await page.fill('#prompt', 'Question lente');
    await page.click('#send');
    await page.click('#new-conversation');
    await page.waitForFunction(() => localStorage.getItem('kex.agent.chat.index')?.includes('conv-quittee')
      || Object.values(localStorage).some((saved) => saved.includes('Réponse tardive.')));
    await page.waitForFunction(() => !document.querySelector('#send').disabled);
    assert.equal(await page.locator('#transcript .turn').count(), 0);
    assert.equal(await page.locator('#conversation-id').isVisible(), false);
  } finally { await context.close(); }
});

await check('le menu Options reste dans l’écran et se referme, au bureau comme au téléphone', async () => {
  for (const viewport of [{ width: 1440, height: 900 }, { width: 390, height: 844 }]) {
    const { context, page } = await chat(viewport, streamed);
    try {
      await page.click('#chat-options > summary');
      const panel = await page.locator('.composer-options-panel').boundingBox();
      assert.ok(panel.x >= 0 && panel.x + panel.width <= viewport.width, `menu de ${panel.x} à ${panel.x + panel.width} px`);
      await page.keyboard.press('Escape');
      assert.equal(await page.locator('.composer-options-panel').isVisible(), false);
    } finally { await context.close(); }
  }
});

await check('parmi plusieurs vues, seule la plus grave s’ouvre, et une vue repliée dit ses réserves', async () => {
  const pick = (tool) => explorerSurfaces.find((view) => view.tool === tool);
  const { context, page } = await chat({ width: 1440, height: 900 }, [['conversation', 'conv-plis'],
    ['surface', pick('kex_recent_changes')], ['surface', pick('kex_deployment_events')],
    ['surface', pick('kex_process_health')], ['surface', pick('kex_catch_up_estimate')],
    ['token', 'Réponse.'], ['done', 'response-complete']]);
  try {
    await page.locator('.turn-copy').waitFor();
    const open = () => page.locator('.a2ui-surface').evaluateAll((views) =>
      views.filter((view) => view.querySelector('.a2ui-fold').open).map((view) => view.dataset.surfaceId));
    // Un déploiement en échec est aussi grave qu'un processus arrêté : la première des deux s'ouvre.
    assert.deepEqual(await open(), ['kex_kex_deployment_events']);
    assert.match(await viewOf(page, 'kex_recent_changes').innerText(), /relevé avec réserves/);
    assert.match(await viewOf(page, 'kex_catch_up_estimate').innerText(), /NE RATTRAPE PAS[\s\S]*Retard : 435 messages/);

    const health = viewOf(page, 'kex_process_health');
    await health.locator('summary').first().click();
    assert.match(await health.innerText(), /Consommateurs/i);
    await viewOf(page, 'kex_deployment_events').locator('summary').first().click();
    assert.deepEqual(await open(), ['kex_kex_process_health']);
    assert.match(await viewOf(page, 'kex_deployment_events').innerText(), /1 en alerte/);
  } finally { await context.close(); }
});

const lagTrend = () => explorerSurfaces.find((view) => view.tool === 'kex_consumer_lag_trend');
const operator = (page, extra = {}) => page.route('**/api/agent/whoami', (route) => route.fulfill({ json: {
  name: 'astreinte', tenant: 'astreinte', roles: ['OPERATOR'], features: { investigations: true, suggestions: false }, ...extra } }));

await check('un chiffre de la réponse ouvre la vue où il figure, un chiffre absent reste du texte', async () => {
  const { context, page, pageErrors } = await chat({ width: 1440, height: 900 }, [['conversation', 'conv-chiffres'],
    ['surface', lagTrend()], ['surface', explorerSurfaces.find((view) => view.tool === 'kex_process_health')],
    ['token', 'Il reste 435 messages, au débit de 4,227 msg/s. Le relevé de 14:32 en comptait 987, dans la version 435.1.2.'],
    ['done', 'response-complete']]);
  try {
    await page.locator('.turn-copy').waitFor();
    const links = page.locator('.bubble .figure-link');
    assert.deepEqual(await links.allInnerTexts(), ['435', '4,227']);
    assert.match(await links.first().getAttribute('title'), /figure dans « Tendance du retard »/);
    // Une seule vue s'ouvre d'elle-même, et ce n'est pas celle-ci : le lien la déplie.
    assert.equal(await viewOf(page, 'kex_consumer_lag_trend').locator('.a2ui-fold').evaluate((fold) => fold.open), false);
    await links.first().click();
    const found = viewOf(page, 'kex_consumer_lag_trend').locator('.figure-found');
    assert.match(await found.innerText(), /^435 messages/);
    const [cell, saisie] = await Promise.all([found.boundingBox(), page.locator('#composer').boundingBox()]);
    assert.ok(cell.y > 0 && cell.y + cell.height < saisie.y, 'la valeur est à l’écran');
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
});

await check('les phrases d’Explorer se lisent en français, l’original reste au survol', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, explorerStream);
  try {
    await page.locator('.turn-copy').waitFor();
    await unfold(page);
    const estimate = viewOf(page, 'kex_catch_up_estimate');
    const said = estimate.getByText(/à ce rythme, le retard de 435 ne baissera pas/);
    assert.match(await said.getAttribute('title'), /the backlog of 435 will not shrink/);
    assert.match(await viewOf(page, 'kex_process_health').innerText(), /EN ERREUR[\s\S]*aucun membre n’est assigné/);
  } finally { await context.close(); }
});

await check('joindre la réponse à une alerte : relue, choisie, puis ajoutée au suivi', async () => {
  const notes = [];
  const alert = (id, title) => ({ id, processId: 'orders', processName: 'Commandes', title, severity: 'ERROR',
    observations: [], decisionIds: [], handling: { episodeId: `ep-${id}`, noteCount: 0 } });
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed, async (target) => {
    await operator(target);
    await target.route('**/api/agent/supervision/alerts', (route) => route.fulfill({ json: [alert('a', 'Retard'), alert('b', 'Rejets')] }));
    await target.route('**/api/agent/supervision/alerts/episodes/*/notes', (route) => {
      notes.push([route.request().url().split('/').at(-2), route.request().postDataJSON().note]);
      return route.fulfill({ json: {} });
    });
  });
  try {
    await page.getByRole('button', { name: 'Joindre à une alerte' }).click();
    assert.match(await page.inputValue('#attach-note'), /^Réponse de l’agent à « Pourquoi billing-consumer prend-il du retard \? » :/);
    // Sans alerte choisie, rien ne part.
    await page.getByRole('button', { name: 'Ajouter la note' }).click();
    assert.deepEqual(notes, []);
    await page.selectOption('#attach-alert', { label: 'Commandes : Rejets' });
    await page.getByRole('button', { name: 'Ajouter la note' }).click();
    await page.waitForFunction(() => document.querySelector('#drawer').hidden);
    assert.equal(notes.length, 1);
    assert.equal(notes[0][0], 'ep-b');
    assert.match(notes[0][1], /40 000 messages attendent/);
  } finally { await context.close(); }
});

await check('ouvrir une investigation transmet la question, jamais la réponse', async () => {
  const opened = [];
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed, async (target) => {
    await operator(target);
    await target.route('**/api/agent/investigations', (route) => {
      if (route.request().method() !== 'POST') return route.fulfill({ json: [] });
      opened.push(route.request().postData());
      return route.fulfill({ status: 201, json: { investigation: { id: 'INV-1' }, duplicate: false } });
    });
  });
  try {
    await page.getByRole('button', { name: 'Ouvrir une investigation' }).click();
    await page.click('#confirm-accept');
    await page.waitForFunction(() => location.hash.startsWith('#/investigations'));
    assert.equal(JSON.parse(opened[0]).alert_name, 'Pourquoi billing-consumer prend-il du retard ?');
    assert.doesNotMatch(opened[0], /40 000/);
  } finally { await context.close(); }
});

await check('sans le rôle d’opérateur, aucun des deux gestes n’est proposé', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed, (target) => operator(target, { roles: ['CHAT'] }));
  try {
    await page.locator('.turn-copy').waitFor();
    await page.waitForTimeout(200);
    assert.deepEqual(await page.locator('.turn-actions button').allInnerTexts(), ['Copier la réponse', 'Exporter (.md)', 'Utile', 'Pas utile', 'Second avis']);
  } finally { await context.close(); }
});

// ── Réponses plus claires, à garder et à partager ──

const waitAnswer = (page) => page.locator('.turn-copy').first().waitFor();

await check('les outils se lisent en mots simples, le technique est replié', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, [['conversation', 'conv-outils'],
    ['tool', { tool: 'kex_consumer_lag', durationMillis: 412, failed: false }],
    ['tool', { tool: 'explorer__kex_consumer_lag', durationMillis: 88, failed: false }],
    ['tool', { tool: 'kex_topic_activity', durationMillis: 9, failed: true }],
    ['tool', { tool: 'outil_maison', durationMillis: 5, failed: false }],
    ['token', answer], ['metadata', { finishReason: 'stop', usage: { inputTokens: 900, outputTokens: 40 },
      routing: { resolvedTask: 'CHAT', endpoint: 'local', model: 'modele-x' } }], ['done', 'response-complete']]);
  try {
    await waitAnswer(page);
    const turn = page.locator('#transcript .turn.agent');
    assert.deepEqual(await turn.locator('.tool-chips .chip').allInnerTexts(),
      ['Retard des consommateurs × 2', 'Activité du topic : échec', 'outil_maison']);
    assert.doesNotMatch(await turn.innerText(), /412 ms|jetons|modele-x/);
    await turn.locator('.turn-tech > summary').click();
    assert.match(await turn.locator('.turn-tech').innerText(), /explorer__kex_consumer_lag[\s\S]*88 ms[\s\S]*40 sortie jetons[\s\S]*modele-x/);
  } finally { await context.close(); }
});

await check('corriger sa dernière question la renvoie sans effacer l’échange, ni un message commencé', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed);
  try {
    await waitAnswer(page);
    const edit = page.getByRole('button', { name: 'Modifier la question' });
    await page.fill('#prompt', 'Un autre message');
    await edit.click();
    assert.equal(await page.inputValue('#prompt'), 'Un autre message');
    await page.fill('#prompt', '');
    await edit.click();
    assert.equal(await page.inputValue('#prompt'), 'Pourquoi billing-consumer prend-il du retard ?');
    await page.fill('#prompt', 'Pourquoi orders prend-il du retard ?');
    await page.press('#prompt', 'Enter');
    await page.waitForFunction(() => document.querySelectorAll('.turn-copy').length === 2);
    assert.equal(await page.locator('#transcript .turn').count(), 4);
    // Seule la dernière question se corrige.
    assert.equal(await page.locator('#transcript .turn.user').last().locator('.turn-edit').count(), 1);
    assert.equal(await edit.count(), 1);
  } finally { await context.close(); }
});

await check('une décision qui attend sur le processus cité donne son lien, sans bouton d’approbation', async () => {
  let reads = 0;
  const decision = (id, processName) => ({ id, processId: id, processName, capability: 'RESTART_CONSUMER', status: 'PENDING_APPROVAL' });
  const { context, page } = await chat({ width: 1440, height: 900 }, [['conversation', 'conv-decision'],
    ['token', 'Le processus « Facturation » attend. Rien sur les commandes.'], ['done', 'response-complete']], async (target) => {
    await operator(target);
    await target.route('**/api/agent/supervision/decisions/pending', (route) => {
      reads += 1;
      return route.fulfill({ json: [decision('dec-1', 'facturation'), decision('dec-2', 'Commande')] });
    });
  });
  try {
    const box = page.locator('#transcript .turn-decisions');
    await box.waitFor();
    assert.equal(await box.innerText(), 'Décision en attente sur facturation : Relancer la consommation. Examiner la décision');
    assert.equal(await box.locator('a').getAttribute('href'), '#/decisions?decision=dec-1');
    assert.equal(await box.locator('button').count(), 0);
    await page.fill('#prompt', 'Et maintenant ?');
    await page.press('#prompt', 'Enter');
    await page.waitForFunction(() => document.querySelectorAll('.turn-copy').length === 2);
    await page.locator('#transcript .turn').last().locator('.turn-decisions').waitFor();
    assert.equal(await box.count(), 1, 'seule la dernière réponse le dit');
    // Rejouer la conversation ne lit les décisions qu'une fois.
    const before = reads;
    await page.click('#open-history');
    await page.locator('#drawer').getByRole('button', { name: /^Reprendre/ }).first().click();
    await box.waitFor();
    await page.waitForTimeout(200);
    assert.equal(await box.count(), 1);
    assert.ok(reads - before <= 2, `${reads - before} lectures`);
  } finally { await context.close(); }
});

await check('une conversation se retrouve par son contenu et se renomme', async () => {
  const { context, page } = await chat({ width: 390, height: 844 }, streamed);
  try {
    await waitAnswer(page);
    await page.evaluate(() => {
      const list = JSON.parse(localStorage.getItem('kex.agent.conversations'));
      list.push({ id: 'autre', label: 'Rejets du matin', updatedAt: new Date().toISOString() });
      localStorage.setItem('kex.agent.conversations', JSON.stringify(list));
      localStorage.setItem('kex.agent.conversation.autre', JSON.stringify([{ role: 'user', text: 'Pourquoi tant de rejets sur <orders> ?' }]));
    });
    await page.click('#open-history');
    const shown = page.locator('#drawer .card:not([hidden]) h3');
    assert.equal(await shown.count(), 2);
    await page.fill('#conversation-search', 'arret assigne');
    assert.deepEqual(await shown.allInnerTexts(), ['Pourquoi billing-consumer prend-il du retard ?']);
    await page.fill('#conversation-search', 'introuvable');
    assert.match(await page.locator('#drawer').innerText(), /Aucune conversation ne contient ces mots/);
    await page.fill('#conversation-search', '<orders>');
    await page.getByRole('button', { name: 'Renommer : Rejets du matin' }).click();
    await page.keyboard.type('<b>Rejets</b> de lundi');
    await page.keyboard.press('Enter');
    await page.getByRole('heading', { name: '<b>Rejets</b> de lundi' }).waitFor();
    assert.equal(await shown.count(), 2);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    // Un message de plus dans une conversation renommée ne lui rend pas son ancien nom.
    assert.equal(await page.evaluate(() => JSON.parse(localStorage.getItem('kex.agent.conversations'))
      .find((row) => row.id === 'autre').label), '<b>Rejets</b> de lundi');
  } finally { await context.close(); }
});

await check('le fichier exporté emporte la question, les vues et les raisons d’absence', async () => {
  const { context, page } = await chat({ width: 1440, height: 900 },
    [...streamed.slice(0, -1), ['surface', lagTrend()], ['done', 'response-complete']]);
  try {
    await waitAnswer(page);
    const [download] = await Promise.all([page.waitForEvent('download'), page.click('.turn-export')]);
    const file = await readFile(await download.path(), 'utf8');
    assert.match(file, /^# Pourquoi billing-consumer prend-il du retard \?\n\nLe groupe \*\*billing-consumer\*\*/);
    assert.match(file, /### Retard des consommateurs/);
    assert.match(file, /\| billing-consumer \|.*\| 40\s000 \| non mesuré \([^)]*r[eé]tention[^)]*\)/i);
    assert.match(file, /\| billing-consumer \| BLOQUÉ \|/);
    assert.match(file, /\nExporté le \d+ \S+ \d{4} à \d\d:\d\d\n$/);
    assert.match(file, /- Retard actuel : 435 messages/);
    assert.match(file, /Outils consultés : `kex_consumer_lag`/);
    assert.doesNotMatch(file, /undefined|\[object|Rafraîchir/);
    // Un tableau est un tableau : autant de colonnes à chaque ligne.
    for (const block of file.split('\n\n').filter((part) => part.startsWith('| '))) {
      const widths = new Set(block.split('\n').map((line) => line.split(/(?<!\\)\|/).length));
      assert.equal(widths.size, 1, block);
    }
    if (process.env.KEX_EXPORT_SAMPLE) console.log(file);
  } finally { await context.close(); }
});

await check('un avis part une fois, sans la question ni la réponse, et se retient', async () => {
  const sent = [];
  const { context, page } = await chat({ width: 390, height: 844 }, [['conversation', 'conv-avis'], ['token', answer],
    ['metadata', { finishReason: 'stop', routing: { resolvedTask: 'CHAT', endpoint: 'local', model: 'm' } }],
    ['done', 'response-complete']], (target) => target.route('**/api/agent/chat/feedback', (route) => {
    sent.push(route.request().postDataJSON());
    return route.fulfill({ status: 204 });
  }));
  try {
    await waitAnswer(page);
    await page.getByRole('button', { name: 'Pas utile' }).click();
    assert.deepEqual(sent, [], 'le motif d’abord');
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.getByRole('button', { name: 'Chiffres faux' }).click();
    await page.getByText('Avis enregistré').waitFor();
    assert.deepEqual(sent, [{ rating: 'UNHELPFUL', reason: 'WRONG_FIGURES', endpoint: 'local' }]);
    await page.click('#open-history');
    await page.locator('#drawer').getByRole('button', { name: /^Reprendre/ }).first().click();
    await page.getByText('Avis enregistré').waitFor();
    assert.equal(await page.getByRole('button', { name: 'Utile', exact: true }).count(), 0);
  } finally { await context.close(); }
});

await browser.close();
if (failures.length) {
  console.error(`\n${failures.length} échec(s) : ${failures.join(', ')}`);
  process.exit(1);
}
console.log('a2ui : ok');
