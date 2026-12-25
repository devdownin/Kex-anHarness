// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const root = resolve('src/main/resources/static');

// Un serveur factice : propositions ARGOS, réconciliation et dérive, interrupteurs comme whoami les dit.
let features = { proposals: true, metricSync: true, requirements: true };
let readings = [];
const operations = [];
const requested = [];
const at = new Date().toISOString();
const proposal = { id: 'p1', componentId: 'order-service', commit: '3f2a9c1', owner: 'team-orders', state: 'PROPOSED',
  proposedAt: at, approvedBy: null, history: [{ from: null, to: 'PROPOSED', actor: 'argos', at, reason: 'Manifeste 3f2a9c1' }],
  content: { processes: [{ processId: 'order-to-invoice', topics: ['orders.created'] }],
    metrics: [{ nfrId: 'NFR-LAG-01', metric: 'consumer_time_lag <img src=x onerror="window.hacked=true">', comparator: 'lte',
      threshold: 30, unit: 's', dataSource: 'kafka_explorer', appliesTo: ['prod'] }],
    unsupervised: ['NFR-CPU-01'], incompatibilities: [{ type: 'CONSUMER_WITHOUT_PRODUCER', subject: 'payments.confirmed',
      components: ['order-service'] }] } };
let driftReports = [];
const move = (to, actor, reason) => {
  proposal.history.push({ from: proposal.state, to, actor, at: new Date().toISOString(), reason });
  proposal.state = to;
};
const html = `<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="/assets/console.css"><main style="margin:0;padding:16px;min-width:0">
<section class="panel" id="proposals-panel" hidden><button id="refresh-proposals">Actualiser</button>
<div class="filters"><button data-proposal-filter="ACTION" aria-pressed="true">À traiter</button><button data-proposal-filter="CURRENT" aria-pressed="false">En vigueur</button><button data-proposal-filter="ALL" aria-pressed="false">Toutes</button></div>
<p id="proposals-note" role="status"></p><div id="proposals-list"></div><section id="proposal-detail"></section><div id="proposals-drift"></div><section id="proposals-requirements" hidden><div id="requirements-list"></div></section></section></main>
<dialog id="confirm"><form method="dialog"><h2 id="confirm-title"></h2><div id="confirm-body"></div><button value="cancel" formnovalidate>Annuler</button><button id="confirm-accept" value="confirm">Confirmer</button></form></dialog><div id="toasts"></div>
<script type="module">import * as proposals from '/assets/proposals.js';import {credentials} from '/assets/core.js';window.proposals=proposals;window.credentials=credentials;proposals.wire();proposals.view();</script>`;
const json = (res, status, body) => { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); };
const server = createServer(async (req, res) => {
  if (req.url === '/api/agent/whoami') return json(res, 200, { name: 'bob', roles: ['OPERATOR'], features });
  if (req.url.startsWith('/api/agent/supervision/')) {
    requested.push(`${req.method} ${req.url}`);
    let body = '';
    for await (const chunk of req) body += chunk;
    const path = req.url.replace('/api/agent/supervision', '');
    if (path === '/proposals') return json(res, 200, [proposal]);
    if (path === '/requirements') return json(res, 200, readings);
    if (path === '/sync/drift') return json(res, 200, driftReports);
    if (path === '/proposals/p1/plan') return json(res, 200, { componentId: 'order-service', environment: 'prod',
      commands: [{ externalKey: 'order-service/NFR-LAG-01/prod', state: 'ACTIVE', metric: { templateType: 'CONSUMER_TIME_LAG' } }],
      skipped: [{ nfrId: 'NFR-O2I-01', reason: 'mesurée par business_events, pas par Explorer' }] });
    operations.push(`${path.split('/').at(-1)} ${body}`);
    if (path === '/proposals/p1/reject') return json(res, 400, { detail: 'jamais appelé dans ce test' });
    if (path === '/proposals/p1/approve') { move('APPROVED', 'alice', JSON.parse(body).reason || 'Approuvée');
      proposal.approvedBy = 'alice'; return json(res, 200, proposal); }
    if (path === '/proposals/p1/apply') {
      move('APPLYING', 'bob', 'Application à Explorer'); move('FAILED', 'bob', 'Explorer indisponible : 503');
      return json(res, 200, { proposal, skipped: [{ nfrId: 'NFR-O2I-01', reason: 'mesurée par business_events' }], findings: [] });
    }
  }
  if (req.url === '/') { res.setHeader('Content-Type', 'text/html'); res.end(html); return; }
  try {
    if (!/^\/assets\/[a-z.-]+$/.test(req.url)) throw new Error();
    res.setHeader('Content-Type', req.url.endsWith('.js') ? 'text/javascript' : 'text/css');
    res.end(await readFile(resolve(root, '.' + req.url)));
  } catch { res.writeHead(404); res.end(); }
});
await new Promise((done) => server.listen(0, '127.0.0.1', done));
const browser = await chromium.launch();
try {
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  const errors = []; page.on('pageerror', (e) => errors.push(String(e)));
  await page.goto(`http://127.0.0.1:${server.address().port}`);
  await page.locator('[data-proposal-id="p1"]').click();
  const detail = page.locator('#proposal-detail');
  assert.match(await detail.innerText(), /NFR-LAG-01/);
  assert.match(await detail.innerText(), /Non supervisées.*NFR-CPU-01/);
  assert.match(await detail.innerText(), /CONSUMER_WITHOUT_PRODUCER/);
  assert.equal(await detail.locator('img').count(), 0, 'les déclarations d’un dépôt sont du texte, jamais du HTML');

  // Le plan se lit sans rien envoyer.
  await page.getByRole('button', { name: 'Voir ce qui serait envoyé' }).click();
  await page.getByText('order-service/NFR-LAG-01/prod', { exact: false }).waitFor();
  assert.match(await detail.innerText(), /NFR-O2I-01 : mesurée par business_events/);
  assert.deepEqual(operations, []);

  // Refuser exige un motif : annuler ne tranche rien.
  await page.getByRole('button', { name: 'Refuser' }).click();
  await page.getByRole('button', { name: 'Annuler' }).click();
  assert.deepEqual(operations, [], 'annuler un refus ne refuse pas');

  await page.getByRole('button', { name: 'Approuver' }).click();
  assert.deepEqual(operations, [], 'ouvrir l’approbation n’approuve pas');
  await page.locator('#confirm-reason').fill('Conforme au catalogue');
  await page.locator('#confirm-accept').click();
  await page.getByRole('button', { name: 'Appliquer à Explorer' }).waitFor();
  assert.deepEqual(operations, ['approve {"reason":"Conforme au catalogue"}'], 'approuver n’applique pas');

  await page.getByRole('button', { name: 'Appliquer à Explorer' }).click();
  await page.locator('#confirm-accept').click();
  await page.getByText('Résultat : En échec', { exact: false }).waitFor();
  assert.match(await detail.innerText(), /Écartée NFR-O2I-01/);
  await page.getByRole('button', { name: 'Reprendre l’application' }).waitFor();
  assert.equal(operations.at(-1), 'apply ');

  // La dérive : l'inconnu se dit comme tel.
  driftReports = [{ componentId: 'order-service', proposalId: 'p1', commit: '3f2a9c1', checkedAt: at, status: 'UNKNOWN',
    findings: ['Explorer indisponible : 503'] }];
  await page.getByRole('button', { name: 'Actualiser' }).click();
  await page.getByText('Inconnu — Explorer illisible').waitFor();

  // Les exigences mesurées : la non tenue d'abord, et sans mesure jamais « 0 » ni « Tenue ».
  const reading = (nfrId, status, extra) => ({ componentId: 'order-service', nfrId, metric: 'http_latency', aggregation: 'p95',
    window: '5m', unit: 'ms', comparator: 'lte', threshold: 500, status, value: null, reason: null, query: null, since: at, checkedAt: at, ...extra });
  readings = [reading('NFR-OK', 'CONFORM', { value: 120 }),
    reading('NFR-VIDE', 'INCONCLUSIVE', { reason: 'aucune mesure <img src=x onerror="window.hacked=true">' }),
    reading('NFR-LAT', 'BREACHED', { value: 620, investigation: 'INV-1', query: `histogram_quantile(0.95, ${'x'.repeat(200)})` })];
  await page.getByRole('button', { name: 'Actualiser' }).click();
  await page.getByText('NFR-LAT', { exact: false }).waitFor();
  const verdicts = page.locator('#requirements-list article');
  assert.match(await verdicts.nth(0).innerText(), /NFR-LAT[\s\S]*Non tenue[\s\S]*620 ms, attendu ≤ 500 ms/);
  assert.match(await verdicts.nth(1).innerText(), /Sans mesure exploitable[\s\S]*non mesurée/);
  assert.match(await verdicts.nth(2).innerText(), /Tenue/);
  assert.equal(await verdicts.nth(0).getByRole('link', { name: 'INV-1' }).getAttribute('href'), '#/investigations');
  assert.equal(await verdicts.nth(1).getByRole('link').count(), 0);
  await verdicts.nth(0).locator('summary').click();

  assert.equal(await page.evaluate(() => window.hacked), undefined);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'pas de débordement horizontal sur mobile');

  // Changer de jeton efface ce qui appartenait à l'autre.
  await page.evaluate(() => window.credentials.set('autre-locataire'));
  assert.equal(await detail.innerText(), '');
  assert.equal(await verdicts.count(), 0);

  // Sans réconciliation : on tranche, sans bouton qui échouerait ni appel à la dérive.
  features = { proposals: true, metricSync: false, requirements: false };
  proposal.state = 'APPROVED';
  const page2 = await browser.newPage();
  page2.on('pageerror', (e) => errors.push(String(e)));
  requested.length = 0;
  await page2.goto(`http://127.0.0.1:${server.address().port}`);
  await page2.locator('[data-proposal-id="p1"]').click();
  await page2.getByText('Réconciliation vers Explorer éteinte', { exact: false }).waitFor();
  assert.equal(await page2.getByRole('button', { name: 'Appliquer à Explorer' }).count(), 0);
  assert.ok(!requested.some((url) => url.includes('/sync/drift') || url.includes('/requirements')));
  assert.equal(await page2.locator('#proposals-requirements').isVisible(), false);

  // Fonction éteinte : le panneau reste caché, sans aucune requête vers les propositions.
  features = { proposals: false, metricSync: false };
  const page3 = await browser.newPage();
  requested.length = 0;
  await page3.goto(`http://127.0.0.1:${server.address().port}`);
  await page3.waitForTimeout(300);
  assert.equal(await page3.locator('#proposals-panel').isVisible(), false);
  assert.deepEqual(requested, []);

  assert.deepEqual(errors, []);
  console.log('✓ propositions : lecture, plan, approbation séparée de l’application, reprise, dérive inconnue, XSS, mobile, fonctions éteintes');
} finally { await browser.close(); await new Promise((done) => server.close(done)); }
