// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Mémoire opérationnelle : ce qu'un opérateur a validé et ce que l'agent a seulement proposé sont
// rangés à part, chaque élément avec sa provenance ; un compartiment indisponible le dit ; la
// recherche d'incidents similaires envoie les labels un par un et montre ce qui les rapproche.
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const root = resolve('src/main/resources/static');
const at = '2026-12-04T10:00:00Z';
const step = (action, actor, source, reason = null) => ({ at, actor, action, reason, source });
const view = {
  generated_at: at, audit_window: 200,
  compartments: [
    { name: 'runbooks', available: true, reason: null, items: [
      { compartment: 'runbooks', id: 'sk-1', title: 'RB-LAG-01 — Rattraper un lag', summary: 'Augmenter les consommateurs',
        validation: 'VALIDATED', proposed_by: 'agent', proposed_at: at, validated_by: 'alice', validated_at: at,
        refs: { runbook_id: 'RB-LAG-01' }, history: [step('Compétence proposée', 'agent', 'enregistrement'),
          step('Compétence approuvée', 'alice', 'audit', 'rejeu concluant')] },
      { compartment: 'runbooks', id: 'sk-2', title: 'Redémarrer <img src=x onerror="window.hacked=true">', summary: 'x',
        validation: 'PENDING', proposed_by: null, proposed_at: at, validated_by: null, validated_at: null,
        refs: {}, history: [step('Compétence proposée', null, 'enregistrement', 'auteur non enregistré')] },
      { compartment: 'runbooks', id: 'sk-3', title: 'Purger la DLQ', summary: 'y', validation: 'REJECTED',
        proposed_by: 'bob', proposed_at: at, validated_by: null, validated_at: null, refs: {},
        history: [step('Compétence rejetée', 'alice', 'audit', 'destructif')] },
    ] },
    { name: 'incidents', available: false, reason: 'kex.agent.investigation.enabled vaut false : aucun incident n’est retenu.', items: [] },
    { name: 'facts', available: true, reason: null, items: [
      { compartment: 'facts', id: 'f-1', title: 'billing redémarre le lundi', summary: 'billing redémarre le lundi',
        validation: 'AGENT_WRITTEN', proposed_by: 'agent', proposed_at: at, validated_by: null, validated_at: null,
        refs: { conversation_id: 'c-1' }, history: [step('Souvenir retenu (remember_fact)', 'agent', 'enregistrement')] },
    ] },
  ],
};
const similarCalls = [];
const html = `<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="/assets/console.css"><main style="margin:0;padding:16px;min-width:0">
<div id="operational-memory"></div><div id="similar-incidents"></div></main><div id="toasts"></div>
<script type="module">import * as memory from '/assets/operational-memory.js';memory.similarPanel();memory.view();</script>`;
const server = createServer(async (req, res) => {
  res.setHeader('Content-Type', 'application/json');
  if (req.url === '/api/agent/operational-memory') { res.end(JSON.stringify(view)); return; }
  if (req.url.startsWith('/api/agent/investigations/memory/incidents/similar')) {
    similarCalls.push(new URL(req.url, 'http://x').searchParams);
    res.end(JSON.stringify([{ incident: { incident_id: 'INC-9', alert_name: 'ConsumerLagHigh', closed_at: at,
      root_cause: 'rebalance en boucle', runbook_id: 'RB-LAG-01', validated_by: 'alice' },
      similarity: 0.8, reasons: ['même alerte', '1 label(s) de périmètre en commun'] }]));
    return;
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
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  const errors = []; page.on('pageerror', (e) => errors.push(String(e)));
  await page.goto(`http://127.0.0.1:${server.address().port}`);
  await page.getByText('Validé par un opérateur (1)').waitFor();

  const validated = page.locator('.memory-column[data-group="validated"]');
  const proposed = page.locator('.memory-column[data-group="proposed"]');
  assert.equal(await validated.locator('.memory-item').count(), 1);
  assert.match(await validated.locator('.provenance').innerText(), /validé par alice/);
  // Le souvenir et la compétence en attente sont du côté non validé, jamais mêlés au reste.
  assert.equal(await proposed.locator('.memory-item').count(), 2);
  assert.match(await proposed.locator('[data-validation="PENDING"] .provenance').innerText(),
    /Proposé par auteur non enregistré le .* · aucune revue à ce jour/);
  assert.match(await proposed.locator('[data-validation="AGENT_WRITTEN"] .provenance').innerText(), /aucune revue prévue/);
  // L'écarté est replié à part, avec qui l'a écarté dans l'historique.
  await page.getByText('Écarté par un opérateur (1)').click();
  await page.locator('[data-validation="REJECTED"] .memory-history summary').click();
  assert.match(await page.locator('[data-validation="REJECTED"] .memory-steps').innerText(), /alice : destructif\s*audit/);
  // Un compartiment indisponible le dit au lieu de passer pour vide.
  assert.match(await page.locator('.source-unavailable[data-compartment="incidents"]').innerText(),
    /source indisponible[\s\S]*investigation\.enabled/);
  // Aucun élément ne se présente comme une preuve.
  assert.equal(await page.locator('.memory-item .provenance', { hasText: 'ne prouve pas' }).count(), 4);

  await page.getByLabel('Alerte').fill('ConsumerLagHigh');
  await page.getByLabel('Labels').fill('topic=orders, group=billing');
  await page.getByRole('button', { name: 'Chercher' }).click();
  await page.getByText('INC-9').waitFor();
  assert.equal(similarCalls.length, 1);
  assert.equal(similarCalls[0].get('alert_name'), 'ConsumerLagHigh');
  assert.deepEqual(similarCalls[0].getAll('label'), ['topic=orders', 'group=billing']);
  assert.match(await page.locator('.similar-list .provenance').innerText(), /confirmé par alice · runbook RB-LAG-01/);
  assert.match(await page.locator('.similar-list').innerText(), /Rapproché par : même alerte/);

  // Rien de renseigné : pas d'appel, un message.
  await page.getByLabel('Alerte').fill('');
  await page.getByLabel('Labels').fill('');
  await page.getByRole('button', { name: 'Chercher' }).click();
  await page.getByText('Renseignez une alerte, un label ou des symptômes.').waitFor();
  assert.equal(similarCalls.length, 1);

  assert.equal(await page.evaluate(() => window.hacked), undefined);
  assert.deepEqual(errors, []);
  console.log('operational-memory.mjs : OK');
} finally {
  await browser.close();
  server.close();
}
