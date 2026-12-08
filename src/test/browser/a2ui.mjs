// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// La vue A2UI de kex_consumer_lag, dessinée par la vraie console à partir de la vue que le serveur
// produit (src/test/resources/a2ui/kex_consumer_lag.view.json, gardée à jour par
// ConsumerLagPresenterTest). Le flux du chat est simulé : ce qui se vérifie ici est le rendu.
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

const sse = (events) => events.map(([name, data]) =>
  `event:${name}\ndata:${typeof data === 'string' ? data : JSON.stringify(data)}\n\n`).join('');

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

async function chat(viewport, events) {
  const context = await browser.newContext({ viewport });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  const pageErrors = [];
  page.on('pageerror', (error) => pageErrors.push(error.message));
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.route('**/api/agent/chat/stream', (route) => route.fulfill({
    status: 200, headers: { 'Content-Type': 'text/event-stream' }, body: sse(events),
  }));
  await page.goto(`${BASE}/#/chat`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  await page.waitForSelector('#view-chat:not([hidden])');
  if (!(await page.isChecked('#stream-mode'))) await page.check('#stream-mode');
  await page.fill('#prompt', 'Pourquoi billing-consumer prend-il du retard ?');
  await page.click('#send');
  await page.waitForSelector('#transcript .turn.agent .bubble:not(.caret)');
  return { context, page, pageErrors };
}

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
    assert.match(await view.locator('.a2ui-badge').first().innerText(), /STALLED/);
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
    { id: 'root', component: 'Column', '@catalogId': 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json', children: ['x', 'y'] },
    { id: 'x', component: 'Button', '@catalogId': 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json', child: 'y' },
    { id: 'y', component: 'Title', text: '<img src=x onerror=alert(1)>' },
  ] });
  const { context, page, pageErrors } = await chat({ width: 1440, height: 900 },
    [['conversation', 'conv-a2ui-2'], ['surface', hostile], ['token', 'Réponse.'], ['done', 'response-complete']]);
  try {
    const turn = page.locator('#transcript .turn.agent').last();
    await turn.locator('.a2ui-surface').waitFor();
    assert.equal(await turn.locator('.a2ui-surface button').count(), 0, 'pas de bouton en phase 1');
    assert.equal(await turn.locator('.a2ui-surface img').count(), 0, 'le texte n’est jamais du HTML');
    assert.match(await turn.locator('[role="heading"]').innerText(), /<img src=x/);
    assert.match(await turn.locator('.turn-surfaces').innerText(), /Vue partielle : 1 élément\(s\) non affiché\(s\) — Composant hors catalogue : Button/);
    assert.deepEqual(pageErrors, []);
  } finally { await context.close(); }
});

await check('sur téléphone, le tableau défile au lieu d’élargir la page', async () => {
  const { context, page } = await chat({ width: 390, height: 844 }, streamed);
  try {
    await page.locator('.a2ui-surface').waitFor();
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    assert.ok(overflow <= 1, `la page déborde de ${overflow} px`);
    if (SHOTS) await page.locator('#transcript .turn.agent').last().screenshot({ path: `${SHOTS}/a2ui-phone.png` });
  } finally { await context.close(); }
});

if (SHOTS) {
  const { context, page } = await chat({ width: 1440, height: 900 }, streamed);
  await page.locator('.a2ui-surface').waitFor();
  await page.locator('#transcript .turn.agent').last().screenshot({ path: `${SHOTS}/a2ui-desktop.png` });
  await context.close();
}

await browser.close();
if (failures.length) {
  console.error(`\n${failures.length} échec(s) : ${failures.join(', ')}`);
  process.exit(1);
}
console.log('a2ui : ok');
