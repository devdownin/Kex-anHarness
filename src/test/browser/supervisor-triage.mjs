// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Le parcours d'un superviseur pendant un incident : la synthèse montre le plus grave d'abord, la
// lecture d'une preuve survit au sondage, et l'assistant de l'incident répond en direct, s'arrête et
// reçoit de quoi enquêter. Supervision et flux du modèle simulés ; le flux est servi par un vrai
// serveur, `route.fulfill` ne sachant pas laisser une réponse ouverte.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/supervisor-triage.mjs
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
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

// Laisse le flux ouvert après un outil démarré : l'état « en cours » que l'opérateur doit voir.
let closed = 0;
const open = createServer((request, response) => {
  const headers = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': '*' };
  if (request.method === 'OPTIONS') { response.writeHead(204, headers); response.end(); return; }
  response.on('close', () => { closed += 1; });
  response.writeHead(200, { ...headers, 'Content-Type': 'text/event-stream' });
  response.write('event: conversation\ndata: conv-triage\n\nevent: tool-start\ndata: {"tool":"kex_consumer_lag"}\n\n');
});
await new Promise((resolve) => { open.listen(0, '127.0.0.1', resolve); });

const browser = await chromium.launch();
const minutes = (count) => new Date(Date.now() + count * 60_000).toISOString();
const seen = minutes(-42);
const last = minutes(-3);
const names = ['Commandes', 'Import', 'Stocks', 'Retours', 'Catalogue', 'Relances', 'Reporting', 'Tarifs', 'Fidélité', 'Facturation'];
const state = { Facturation: 'ERROR', Commandes: 'WARNING', Fidélité: 'UNKNOWN' };
const processes = names.map((name) => ({ processId: name.toLowerCase(), name, state: state[name] || 'OK', lastRun: last,
  durationMillis: 1000, delayMillis: 0, note: 'relevé', coverage: { complete: true, stopReason: 'EXHAUSTED', notReached: [], detail: null } }));
const alerts = [{ id: 'facturation::retard', processId: 'facturation', processName: 'Facturation', title: 'Facturation en retard',
  severity: 'ERROR', occurrences: 14, firstSeenAt: seen, lastSeenAt: last, analysis: 'Le groupe ne lit plus.',
  probableCause: 'rééquilibrage bloqué', confidence: 0.8, recommendation: null, decisionIds: [], pendingDecisionId: null,
  observations: [{ label: 'Retard', value: '5 400', tool: 'kex_consumer_lag' }] }];

async function openConsole(view, { cycle = () => 'c42' } = {}) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, bypassCSP: true });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  let polls = 0;
  await page.route('**/api/agent/supervision/overview', async (route) => {
    try {
      const response = await route.fetch();
      const body = await response.json();
      await route.fulfill({ response, json: { ...body, processes, alerts, incidents: [], processesMonitored: processes.length,
        lastCycle: { id: cycle(), startedAt: last, finishedAt: last, events: [] },
        agent: { ...body.agent, lastCycleAt: last, lastCycleId: cycle() } } });
      polls += 1;
    } catch (error) {
      if (!/disposed|closed/i.test(error.message)) throw error;
    }
  });
  await page.route('**/api/agent/supervision/decisions', (route) => route.fulfill({ json: [] }));
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  // `online` déclenche le même sondage que la minuterie de 15 s, sans l'attendre.
  const poll = async () => {
    const before = polls;
    await page.evaluate(() => dispatchEvent(new Event('online')));
    const limit = Date.now() + 8000;
    while (polls === before) {
      assert.ok(Date.now() < limit, 'le sondage n’a pas eu lieu');
      await page.waitForTimeout(50);
    }
    await page.waitForTimeout(300);
  };
  return { context, page, poll };
}

await check('la synthèse met le processus en erreur en tête, même déclaré au-delà des huit lignes', async () => {
  const { context, page } = await openConsole('overview');
  try {
    await page.waitForSelector('#overview-processes tbody tr');
    const rows = await page.$$eval('#overview-processes tbody tr', (nodes) => nodes.map((node) => node.cells[0].innerText.trim()));
    assert.equal(rows.length, 8);
    assert.deepEqual(rows.slice(0, 4), ['Facturation', 'Commandes', 'Fidélité', 'Import']);
  } finally { await context.close(); }
});

await check('le sondage garde la preuve ouverte et la fiche en place, un nouveau cycle la redessine', async () => {
  let current = 'c42';
  const { context, page, poll } = await openConsole('incidents', { cycle: () => current });
  try {
    await page.click('.evidence-node > summary');
    await page.$eval('.incident-detail', (node) => { node.dataset.temoin = 'meme'; });
    await poll();
    assert.equal(await page.$eval('.evidence-node', (node) => node.open), true);
    assert.equal(await page.$eval('.incident-detail', (node) => node.dataset.temoin), 'meme', 'données identiques : même nœud');
    current = 'c43';
    await poll();
    assert.equal(await page.$eval('.incident-detail', (node) => node.dataset.temoin), undefined, 'nouveau cycle : fiche neuve');
    assert.equal(await page.$eval('.evidence-node', (node) => node.open), true, 'la preuve lue reste ouverte');
  } finally { await context.close(); }
});

await check('l’assistant d’incident montre l’outil en cours, s’arrête, et laisse la vue s’actualiser', async () => {
  const { context, page, poll } = await openConsole('incidents');
  try {
    // Un flux laissé ouvert, servi par le serveur local : fetch y est redirigé dans la page.
    await page.evaluate((url) => {
      const native = window.fetch;
      window.fetch = (target, init) => {
        if (!String(target).endsWith('/chat/stream')) return native(target, init);
        window.sentBody = init.body;
        return native(url, { method: 'POST', signal: init.signal });
      };
    }, `http://127.0.0.1:${open.address().port}/`);
    await page.click('.incident-detail-head button.primary');
    await page.fill('#context-chat-prompt', 'Quelle est la cause ?');
    await page.press('#context-chat-prompt', 'Enter');
    await page.waitForSelector('#context-chat-transcript .chip.running');
    assert.match(await page.innerText('#context-chat-transcript'), /Retard des consommateurs/);
    const sent = await page.evaluate(() => JSON.parse(window.sentBody).message);
    assert.ok(sent.includes(`Vu depuis ${seen}`), 'le début de l’incident est transmis');
    assert.match(sent, /Retard=5 400 \[kex_consumer_lag\]/);
    assert.match(sent, /\(facturation\)/);
    await poll();
    const overflow = await page.$eval('#context-chat-form', (node) => {
      const box = node.getBoundingClientRect();
      return [...node.querySelectorAll('textarea, button:not([hidden]), a')]
        .filter((item) => item.getBoundingClientRect().right > box.right - 8 || item.getBoundingClientRect().left < box.left + 8).length;
    });
    assert.equal(overflow, 0, 'aucune commande ne touche le bord du panneau');
    const field = await page.locator('#context-chat-prompt').boundingBox();
    assert.ok(field.width > 300, `la saisie garde la largeur du panneau (${field.width} px)`);
    await page.click('#context-chat-abort');
    await page.waitForFunction(() => document.querySelector('#context-chat-transcript').innerText.includes('Réponse arrêtée'));
    assert.equal(await page.isEnabled('#context-chat-send'), true);
    assert.equal(await page.isHidden('#context-chat-abort'), true);
    assert.equal(await page.locator('#context-chat-transcript .chip.running').count(), 0);
    // La page affiche l'arrêt avant que le serveur ne voie la connexion tomber : on attend ce second fait.
    const limit = Date.now() + 5000;
    while (closed === 0 && Date.now() < limit) await page.waitForTimeout(20);
    assert.ok(closed > 0, 'l’arrêt ferme la connexion : le serveur cesse de travailler');
  } finally { await context.close(); }
});

await browser.close();
open.closeAllConnections();
open.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}
