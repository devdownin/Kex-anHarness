// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Vue Investigations : liste, fiche (score calculé par le harnais, preuves, transitions), escalade
// avec motif obligatoire, et l'état « éteint » quand le moteur n'est pas activé.
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const root = resolve('src/main/resources/static');
let disabled = false;
const posts = [];
const now = new Date().toISOString();
const evidence = (id, tool) => ({ evidence_id: id, tool, observation: 'observé' });
const investigation = {
  id: 'INV-20261203-080000-abcdef', tenant: 't', state: 'INVESTIGATING', budget: { max_tool_calls: 12, max_tokens: 200000 },
  alert: { alert_name: 'Lag <img src=x onerror="window.hacked=true">', source: 'alertmanager' },
  created_at: now, updated_at: now, tool_calls: 3, tokens: 600, diagnosis: null,
  signals: [{ alert_name: 'PgPoolExhausted', source: 'prometheus', received_at: now,
    reason: 'voisins directs : pg-orders-prod — order-processor-service' }],
  hypotheses: [
    { hypothesis_id: 'HYP-DB', statement: 'Verrou exclusif sur orders_audit_log', status: 'SUPPORTED', confidence_score: 0.8499,
      supporting_evidence: [evidence('EV-001', 'db.get_active_locks')], refuting_evidence: [], missing_checks: ['[bloquant] lire pg_locks'] },
    { hypothesis_id: 'HYP-DEPLOY', statement: 'Déploiement v2.14.3', status: 'PROPOSED', confidence_score: null,
      supporting_evidence: [], refuting_evidence: [], missing_checks: [] },
  ],
  observations: [
    { evidence_id: 'EV-001', tool: 'db.get_active_locks', source: 'pg-orders-prod', status: 'SUCCESS', executed_at: now,
      measured: true, documentary: false, stop_reason: 'EXHAUSTED' },
    { evidence_id: 'EV-002', tool: 'memory.get_validated_runbook', source: 'kex-memory', status: 'SUCCESS', executed_at: now,
      measured: true, documentary: true, stop_reason: 'NOT_REPORTED' },
  ],
  events: [{ from: null, to: 'INGESTED', at: now, reason: 'alerte Lag' }, { from: 'HYPOTHESIZING', to: 'INVESTIGATING', at: now, reason: 'collecte bornée ouverte' }],
};
let ledgerStatus = 200;
const ledger = { confidence_threshold: 0.85, hypotheses: [
  { hypothesis_id: 'HYP-DB', blockers: ['moins de deux sources distinctes à l’appui (1)'], evidence: [
    { evidence_id: 'EV-001', tool: 'db.get_active_locks', role: 'supporting', counted: true, ignored_reason: null },
    { evidence_id: 'EV-404', tool: 'db.get_active_locks', role: 'supporting', counted: false, ignored_reason: 'aucun appel enregistré sous cet identifiant' }] },
  { hypothesis_id: 'HYP-DEPLOY', blockers: [], evidence: [] }],
  memory: [{ incident_id: 'INC-1', investigation_id: 'INV-old', alert_name: 'Lag', closed_at: now, root_cause: 'verrou <b>audit</b>',
    similarity: 0.7, reasons: ['même alerte', '1 label(s) de périmètre en commun'] }] };
const summary = { id: investigation.id, state: investigation.state, alert_name: investigation.alert.alert_name, source: 'alertmanager',
  created_at: now, updated_at: now, tool_calls: 3, tokens: 600, budget: investigation.budget, hypotheses: 2, diagnosis: null };
const html = `<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="/assets/console.css"><main style="margin:0;padding:16px;min-width:0">
<button id="refresh-investigations">Actualiser</button><div id="investigation-list"></div><section id="investigation-detail" hidden></section></main>
<dialog id="confirm"><form method="dialog"><h2 id="confirm-title"></h2><div id="confirm-body"></div><button value="cancel" formnovalidate>Annuler</button><button id="confirm-accept" value="confirm">Confirmer</button></form></dialog><div id="toasts"></div>
<script type="module">import * as investigations from '/assets/investigations.js';investigations.wire();investigations.view();</script>`;
const server = createServer(async (req, res) => {
  res.setHeader('Content-Type', 'application/json');
  if (req.url === '/api/agent/whoami') { res.end(JSON.stringify({ name: 'op', features: { investigations: !disabled } })); return; }
  if (req.url.startsWith('/api/agent/investigations')) {
    if (disabled) { res.writeHead(404); res.end('{"detail":"disabled"}'); return; }
    if (req.method === 'POST') {
      let body = ''; for await (const chunk of req) body += chunk;
      posts.push({ url: req.url, body: body ? JSON.parse(body) : null });
      investigation.state = 'ESCALATED'; summary.state = 'ESCALATED';
      res.end(JSON.stringify(investigation)); return;
    }
    if (req.url.endsWith('/ledger')) {
      if (ledgerStatus !== 200) { res.writeHead(ledgerStatus); res.end('{"detail":"panne"}'); return; }
      res.end(JSON.stringify(ledger)); return;
    }
    res.end(JSON.stringify(req.url === '/api/agent/investigations' ? [summary] : investigation)); return;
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
  await page.getByRole('button', { name: `Ouvrir la fiche ${investigation.id}` }).waitFor();
  assert.match(await page.locator('#investigation-list').innerText(), /3 \/ 12/, 'les appels se lisent contre leur budget');
  await page.getByRole('button', { name: `Ouvrir la fiche ${investigation.id}` }).click();
  const sheet = page.locator('#investigation-detail');
  await sheet.getByText('Verrou exclusif sur orders_audit_log').waitFor();
  const text = await sheet.innerText();
  assert.match(text, /score calculé 0\.849/, "le score affiché est celui du harnais, jamais arrondi jusqu’au seuil");
  assert.match(text, /score non calculé/, 'un score absent n’est pas un zéro');
  assert.match(text, /document \(oriente, ne prouve pas\)/);
  assert.match(text, /\[bloquant\] lire pg_locks/);
  assert.equal(await page.locator('img').count(), 0, 'le nom d’alerte est du texte, jamais du HTML');
  assert.match(text, /Signaux rattachés \(1\)/);
  assert.match(text, /PgPoolExhausted/);
  assert.match(text, /voisins directs : pg-orders-prod — order-processor-service/);
  // Registre : seuil, verrou, sort de chaque preuve citée, appels cités, mémoire liée.
  assert.match(text, /seuil de confiance 0\.85/);
  assert.match(text, /Ce qui la retient sous le seuil :\s*moins de deux sources distinctes/);
  assert.equal(await sheet.locator('.evidence-verdicts li[data-counted="true"]').count(), 1);
  assert.match(await sheet.locator('.evidence-verdicts li[data-counted="false"]').innerText(),
    /EV-404[\s\S]*écartée : aucun appel enregistré/);
  assert.match(await sheet.locator('tr', { hasText: 'EV-001' }).innerText(), /HYP-DB/);
  assert.match(await sheet.locator('tr', { hasText: 'EV-002' }).innerText(), /aucune hypothèse/);
  assert.match(text, /Mémoire liée \(1\)[\s\S]*ne prouvent rien[\s\S]*INC-1/);
  assert.equal(await sheet.locator('.linked-incidents b').count(), 0, 'la cause retenue est du texte');

  assert.equal(await sheet.getByRole('button', { name: `Lancer : ${investigation.id}` }).count(), 0,
    'une investigation déjà en cours ne se relance pas');
  await page.getByRole('button', { name: `Escalader : ${investigation.id}` }).click();
  await page.locator('#confirm-accept').click();
  assert.equal(posts.length, 0, 'un motif est exigé avant d’escalader');
  await page.locator('#confirm-reason').fill('base de données injoignable');
  await page.locator('#confirm-accept').click();
  await page.getByText('Investigation escaladée.').waitFor();
  assert.deepEqual(posts, [{ url: `/api/agent/investigations/${investigation.id}/escalate`, body: { reason: 'base de données injoignable' } }]);

  // Un registre illisible se dit sans emporter la fiche.
  ledgerStatus = 500;
  await page.reload();
  await page.getByRole('button', { name: `Ouvrir la fiche ${investigation.id}` }).click();
  await sheet.getByText('Verrou exclusif sur orders_audit_log').waitFor();
  assert.match(await sheet.innerText(), /Registre des preuves illisible/);
  assert.match(await sheet.innerText(), /À l’appui : EV-001/);
  ledgerStatus = 200;

  posts.length = 0;
  investigation.state = 'INGESTED'; summary.state = 'INGESTED';
  await page.reload();
  await page.getByRole('button', { name: `Ouvrir la fiche ${investigation.id}` }).click();
  await page.getByRole('button', { name: `Lancer : ${investigation.id}` }).click();
  await page.locator('#confirm-accept').click();
  await page.getByText('Investigation lancée').waitFor();
  assert.deepEqual(posts.map((post) => post.url), [`/api/agent/investigations/${investigation.id}/run`]);

  posts.length = 0;
  investigation.state = 'CONFIRMING'; summary.state = 'CONFIRMING'; investigation.diagnosis = 'HYP-DB';
  await page.reload();
  await page.getByRole('button', { name: `Ouvrir la fiche ${investigation.id}` }).click();
  await page.getByRole('button', { name: `Infirmer : ${investigation.id}` }).waitFor();
  await page.getByRole('button', { name: `Confirmer : ${investigation.id}` }).click();
  await page.locator('#confirm-reason').fill('lag résorbé');
  await page.locator('#confirm-accept').click();
  await page.getByText('Diagnostic confirmé').waitFor();
  assert.deepEqual(posts, [{ url: `/api/agent/investigations/${investigation.id}/confirm`,
    body: { confirmed: true, reason: 'lag résorbé' } }]);

  disabled = true;
  const off = await browser.newPage();
  await off.goto(`http://127.0.0.1:${server.address().port}`);
  await off.getByText('Investigations automatiques désactivées.').waitFor();
  assert.equal(await page.evaluate(() => window.hacked), undefined);
  assert.deepEqual(errors, []);
  console.log('investigations.mjs : OK');
} finally {
  await browser.close();
  server.close();
}
