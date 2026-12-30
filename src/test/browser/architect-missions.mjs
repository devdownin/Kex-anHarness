// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// La mission d'architecture dans l'espace utilisateur : qui la voit, lancement, suivi, arrêt, panne.
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || 'playwright').then((m) => m.default || m);
const root = resolve('src/main/resources/static');
let enabled = true; let rows = []; const posts = [];
const mission = (changes) => ({ id: 'm1', source: '/target/orders', outputDir: '/audit-output/orders', actor: 'alice', status: 'RUNNING', phase: 'Lecture du code',
  title: 'OrderController <img src=x onerror=alert(1)>', steps: 3, message: null, startedAt: '2026-12-30T08:00:00Z', updatedAt: '2026-12-30T08:01:00Z',
  progress: { reading: '4/39', set_aside: [], spending: { calls: 3, tokens: 9000, calls_without_tokens: 0, cost_usd: 0.12, known_cost_usd: 0.12, calls_without_cost: 0, limit_usd: 5 } }, ...changes });
const server = createServer(async (req, res) => {
  const path = req.url.split('?')[0]; const token = req.headers.authorization;
  const json = (body, status = 200) => { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); };
  if (path === '/api/agent/whoami') return json({ name: 'alice', tenant: 'equipe', roles: token === 'Bearer chat' ? ['CHAT'] : ['OPERATOR'] });
  if (path.startsWith('/api/agent/architect/missions')) {
    assert.notEqual(token, 'Bearer chat', 'un compte CHAT ne doit rien demander');
    if (!enabled) return json({ detail: 'absent' }, 404);
    if (req.method === 'GET') return json(rows);
    let body = ''; for await (const chunk of req) body += chunk;
    posts.push([path, body]);
    if (path.endsWith('/stop')) { rows = [mission({ status: 'STOPPED', message: 'Arrêtée à la demande ; relancer reprend ici.' })]; return json(rows[0]); }
    if (JSON.parse(body).source === '/interdit') return json({ detail: '`myarchitec.yml` interdit l’IA sur ce dépôt (`ai: false`).' }, 400);
    rows = [mission({})]; return json(rows[0], 202);
  }
  if (path.startsWith('/api/')) return json([]);
  try {
    const name = path === '/app' ? 'app/index.html' : path.slice(1);
    if (name.includes('..')) throw new Error();
    res.setHeader('Content-Type', name.endsWith('.js') ? 'text/javascript' : name.endsWith('.css') ? 'text/css' : 'text/html');
    res.end(await readFile(resolve(root, name)));
  } catch { res.writeHead(404); res.end(); }
});
await new Promise((done) => server.listen(0, '127.0.0.1', done));
const browser = await chromium.launch();
async function connect(key, width = 1280) {
  const page = await (await browser.newContext({ viewport: { width, height: 900 } })).newPage();
  page.on('dialog', () => { throw new Error('le titre d’une étape ne doit pas s’exécuter'); });
  await page.goto(`http://127.0.0.1:${server.address().port}/app#/new`);
  await page.locator('#account').click(); await page.locator('#access-key').fill(key); await page.locator('#connect').click();
  await page.getByText('Connecté : alice').waitFor();
  return page;
}
try {
  const chat = await connect('chat');
  assert.equal(await chat.locator('#architect-missions').isHidden(), true);
  enabled = false;
  const off = await connect('operator');
  await off.waitForTimeout(200);
  assert.equal(await off.locator('#architect-missions').isHidden(), true);
  enabled = true;
  for (const width of [1280, 360]) {
    rows = []; posts.length = 0;
    const page = await connect('operator', width);
    await page.locator('#architect-missions').waitFor();
    await page.locator('#architect-mission-source').fill('/interdit'); await page.locator('#architect-mission-output').fill('/audit-output/x');
    await page.locator('#architect-mission-start').click();
    await page.getByText('interdit l’IA sur ce dépôt').waitFor();
    await page.locator('#architect-mission-source').fill('/target/orders'); await page.locator('#architect-mission-output').fill('/audit-output/orders');
    await page.locator('#architect-mission-start').click();
    await page.getByText('orders · En cours').waitFor();
    assert.deepEqual(JSON.parse(posts[1][1]), { source: '/target/orders', outputDir: '/audit-output/orders', depth: 'standard', budgetUsd: 5 });
    await page.getByText('Lecture du code : OrderController <img', { exact: false }).waitFor();
    await page.getByText('Code expliqué : 4/39 sujets').waitFor();
    if (process.env.KEX_SHOT) await page.locator('#architect-missions').screenshot({ path: `${process.env.KEX_SHOT}-${width}.png` });
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth), false, `débordement à ${width}`);
    await page.getByRole('button', { name: 'Arrêter après cette étape' }).click();
    await page.getByText('orders · Arrêtée').waitFor();
    await page.getByRole('button', { name: 'Reprendre' }).click();
    await page.getByText('orders · En cours').waitFor();
    assert.equal(posts.at(-1)[0], '/api/agent/architect/missions');
  }
  console.log('✓ mission d’architecture : visibilité, lancement, suivi, arrêt et reprise');
} finally { await browser.close(); server.close(); }
