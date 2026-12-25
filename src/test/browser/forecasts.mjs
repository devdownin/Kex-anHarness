// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Contrat UI sur les vrais modules : aucune dépendance Kafka, LLM ou modèle TimesFM.
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const root = resolve('src/main/resources/static');
let scenario = 'ready';
let metricReads = 0;
const now = Date.now();
const envelope = (data) => ({ data, coverage: { complete: true }, warnings: [], truncated: false, unavailable: null });
const measured = (value) => envelope({ measured: true, value });
const unknown = () => envelope({ measured: false, reason: 'Qualité non mesurée' });
const metric = { seriesId: 's1', metricId: 'Lag commandes', environment: 'prod', unit: 'messages', horizon: 60 };
const history = { seriesId: 's1', inputFingerprint: 'i1', profileFingerprint: 'p1', points: [
  { endAt: now - 120000, value: 0, imputed: false }, { endAt: now - 60000, value: null, imputed: false },
  { endAt: now, value: 4, imputed: true },
] };
function detail(id) {
  const at = scenario === 'stale' ? now - 1000 : now + 3600000;
  return { seriesId: id, forecast: measured({ context: { ...history, definitionVersion: 'v1' }, state: 'READY', strategy: scenario === 'fallback' ? 'LAST_VALUE' : 'TIMESFM',
    visibility: 'SHADOW', generatedAt: now, forecast: { seriesId: id, outputUnit: 'messages', modelId: 'timesfm', modelRevision: 'pinned', points: [
      { at: now + 600000, central: 6, q10: 4, q50: 6, q90: 8 }, { at, central: 10, q10: 8, q50: 10, q90: 12 },
    ] } }), history: measured({ ...history, inputFingerprint: scenario === 'mismatch' ? 'other' : 'i1' }),
  quality: ['unknown', 'dashboard-unknown'].includes(scenario) ? unknown() : measured({ evaluatedPoints: 60, evaluatedThrough: now - 60000,
    timesfmMetrics: { mae: 1.25, mase: null, meanPinballLoss: 0.3, q10Q90Coverage: 0.8, meanIntervalWidth: 4 },
    baselineMae: { LAST_VALUE: 2, MOVING_AVERAGE: 3, SEASONAL_NAIVE: 1.5, LINEAR_TREND: 2.5 } }) };
}
const server = createServer(async (req, res) => {
  if (req.url.startsWith('/api/agent/forecasts')) {
    res.setHeader('Content-Type', 'application/json');
    if (scenario === 'http-error') { res.writeHead(503); res.end('{"detail":"Serveur temporairement indisponible"}'); return; }
    let body;
    if (req.url.endsWith('/readiness')) {
      res.end(JSON.stringify({ connection: 'kafka-explorer', checkedAt: now, ready: scenario !== 'empty', checks: [
        { id: 'connection', state: 'READY', detail: 'Découverte fraîche réussie', action: '' },
        { id: 'visible-series', state: scenario === 'empty' ? 'BLOCKED' : 'READY', detail: scenario === 'empty' ? 'Aucune série autorisée visible' : 'Une série visible', action: scenario === 'empty' ? 'Vérifier les environnements autorisés.' : '' },
      ] })); return;
    }
    if (req.url.endsWith('/metrics')) metricReads++;
    if (req.url.endsWith('/resources')) {
      const id = req.url.split('/').at(-2);
      body = scenario === 'no-provenance' ? { unavailable: 'Provenance non communiquée' } : {
        seriesId: id, environment: id === 's1' ? 'prod' : 'dev', definitionVersion: scenario === 'resource-mismatch' ? 'v2' : 'v1',
        topics: ['orders'], groups: ['orders-consumer'], processes: [{ id: 'order-integration', name: 'Commandes' }],
      };
      res.end(JSON.stringify(body)); return;
    }
    if (req.url.endsWith('/metrics')) body = scenario === 'unavailable' ? { unavailable: 'Outil absent' } : envelope(scenario === 'empty' ? [] : [
      { ...metric, metricId: scenario === 'xss' ? '<img src=x onerror="window.hacked=true">' : metric.metricId },
      { ...metric, seriesId: 's2', environment: 'dev', metricId: 'Lag dev' },
    ]);
    else if (req.url.endsWith('/breaches')) body = scenario === 'breach-error' ? { unavailable: 'Lecture refusée' } : envelope(['breach', 'below', 'breach-mismatch', 'dashboard-unknown'].includes(scenario) ? [
      { windowEndAt: now + 3600000, generatedAt: now, inputFingerprint: scenario === 'breach-mismatch' ? 'other' : 'i1', profileFingerprint: 'p1',
        threshold: { seriesId: 's1', threshold: scenario === 'below' ? 9 : 5, direction: scenario === 'below' ? 'BELOW' : 'ABOVE', visibility: 'SHADOW' } },
      { windowEndAt: now - 1000, generatedAt: now, threshold: { seriesId: 's1', threshold: 999, direction: 'ABOVE', visibility: 'SHADOW' } },
      { windowEndAt: now + 3600000, generatedAt: now, threshold: { seriesId: 's2', threshold: 20, direction: 'ABOVE', visibility: 'ACTIVE' } },
    ] : []);
    else body = detail(req.url.split('/').at(-1));
    res.end(JSON.stringify(body)); return;
  }
  if (req.url === '/') {
    res.setHeader('Content-Type', 'text/html');
    res.end('<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><link rel="stylesheet" href="/assets/console.css"><main style="margin:0;padding:16px;min-width:0"><h1>Prévisions</h1><label><input type="checkbox" id="forecast-auto-refresh"> Actualiser automatiquement (60 s)</label><p id="forecast-refresh-status"></p><button id="check-forecast-readiness">Vérifier la préparation MCP</button><div id="forecast-readiness"></div><div id="forecast-content"></div><section><h2>Risques à venir</h2><div id="forecast-dashboard-content"></div></section></main><script type="module">import * as f from "/assets/forecasts.js"; window.forecasts=f; f.wire(); f.setActive(true); f.view();</script>'); return;
  }
  try {
    if (!/^\/assets\/[a-z.-]+$/.test(req.url)) throw new Error('path');
    res.setHeader('Content-Type', req.url.endsWith('.js') ? 'text/javascript' : 'text/css');
    res.end(await readFile(resolve(root, '.' + req.url)));
  } catch { res.writeHead(404); res.end(); }
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const browser = await chromium.launch(process.env.CHROMIUM_EXECUTABLE ? { executablePath: process.env.CHROMIUM_EXECUTABLE } : {});
try {
  const page = await browser.newPage({ viewport: { width: 1280, height: 900 } });
  const errors = []; page.on('pageerror', (error) => errors.push(String(error)));
  const base = `http://127.0.0.1:${server.address().port}`;
  async function load(mode) { scenario = mode; await page.goto(base); await page.waitForFunction(() => Boolean(window.forecasts)); await page.waitForFunction(() => !document.body.textContent.includes('Lecture des prévisions existantes…') && !document.body.textContent.includes('Lecture de l’historique et de la qualité…')); }
  await load('empty');
  await page.getByRole('button', { name: 'Vérifier la préparation MCP' }).click();
  await page.getByText('Préparation MCP bloquée', { exact: true }).waitFor();
  assert.match(await page.locator('#forecast-readiness').innerText(), /Vérifier les environnements autorisés/);
  await load('ready');
  assert.equal(await page.getByRole('link', { name: 'Topic : orders', exact: true }).getAttribute('href'), '#/integrations?topic=orders');
  assert.match(await page.getByRole('link', { name: 'Diagnostiquer le groupe : orders-consumer' }).getAttribute('href'), /#\/chat\?draft=/);
  assert.equal(await page.getByRole('link', { name: 'Processus : Commandes' }).getAttribute('href'), '#/processes?processus=order-integration');
  assert.match(await page.locator('body').innerText(), /Mode observation/);
  assert.equal(await page.locator('.forecast-band').count(), 1);
  // Le modèle face aux méthodes simples, la plus faible erreur d'abord.
  assert.deepEqual(await page.locator('.error-label').allInnerTexts(), ['TimesFM', 'Saisonnalité naïve', 'Dernière valeur', 'Tendance linéaire', 'Moyenne glissante']);
  assert.match(await page.locator('.forecast-errors').innerText(), /TimesFM s’est moins trompé que chaque méthode simple/);
  const [curve, sheet] = await Promise.all(['.forecast-chart', '.forecast-stats'].map((s) => page.locator(s).first().boundingBox()));
  assert.ok(curve.y < sheet.y, 'la fiche technique précède la courbe');
  assert.equal(await page.locator('#forecast-series option').count(), 1);
  await page.getByText('Voir les valeurs et les imputations', { exact: true }).click();
  assert.match(await page.locator('tbody').innerText(), /Historique imputé/);
  // La règle CSS l'emportait sur l'attribut `fill="none"` : l'historique se dessinait en aplats.
  assert.deepEqual(await page.locator('path.forecast-history-line, path.forecast-future-line').evaluateAll((paths) =>
    paths.map((path) => getComputedStyle(path).fill)), ['none', 'none']);
  const analyse = await page.getByRole('link', { name: 'Analyser avec l’agent' }).boundingBox();
  assert.ok(analyse.width < 400 && analyse.height >= 32, `l’action garde la forme d’un bouton (${analyse.width}×${analyse.height})`);
  const rows = await page.locator('tbody tr').allTextContents();
  assert.ok(rows[0].includes('0')); assert.ok(rows[1].includes('Non mesuré'));
  const href = await page.getByRole('link', { name: 'Analyser avec l’agent' }).getAttribute('href');
  assert.match(decodeURIComponent(href), /série s1, environnement prod/);
  assert.match(decodeURIComponent(href), /Constat actuel.*Prévision.*Qualité.*Limites.*Vérifications proposées/);
  await page.getByText('Comprendre la qualité', { exact: true }).click();
  assert.match(await page.locator('body').innerText(), /Écart absolu moyen/);
  await page.locator('#forecast-environment').selectOption('dev');
  await page.waitForFunction(() => document.querySelector('#forecast-series')?.value === 's2');
  assert.match(await page.locator('#forecast-series').innerText(), /Lag dev/);
  await load('unknown'); assert.match(await page.locator('body').innerText(), /Qualité non mesurée/);
  await load('fallback'); assert.equal(await page.locator('.forecast-band').count(), 0);
  assert.match(await page.locator('body').innerText(), /baseline sans intervalle/);
  await load('stale'); assert.match(await page.locator('body').innerText(), /Prévision expirée/);
  await load('mismatch'); assert.match(await page.locator('body').innerText(), /Historique renouvelé/);
  await load('xss'); assert.equal(await page.locator('#forecast-content img').count(), 0);
  assert.equal(await page.evaluate(() => window.hacked), undefined);
  await load('breach-error'); assert.match(await page.locator('body').innerText(), /Lecture refusée/);
  assert.doesNotMatch(await page.locator('body').innerText(), /Aucun dépassement/);
  await load('breach');
  assert.equal(await page.locator('.forecast-threshold-line').count(), 1);
  assert.equal(await page.locator('.forecast-breach-point').count(), 1);
  assert.equal(await page.getByRole('button', { name: 'Voir cette prévision' }).count(), 1);
  assert.match(await page.locator('body').innerText(), /au-dessus de 5 messages/);
  assert.doesNotMatch(await page.locator('body').innerText(), /au-dessus de (999|20)/);
  await page.getByRole('button', { name: 'Voir cette prévision' }).click();
  await page.waitForFunction(() => document.querySelector('#forecast-series')?.value === 's1');
  await page.evaluate(() => window.forecasts.dashboard());
  assert.equal(await page.locator('.forecast-risk-card').count(), 2, 'Les risques des deux environnements sont visibles, les risques expirés exclus');
  assert.match(await page.locator('#forecast-dashboard-content').innerText(), /2 dépassement.*prochaine échéance/s);
  assert.equal(await page.locator('.forecast-chart.mini').count(), 1, 'seule la prochaine échéance est dessinée');
  assert.equal(await page.locator('.forecast-chart.mini .forecast-threshold-line').count(), 1);
  assert.equal(await page.locator('#forecast-dashboard-content .forecast-risk-card').first().locator('.forecast-chart').count(), 1);
  assert.match(await page.locator('#forecast-dashboard-content').textContent(), /Qualité réalisée.*60 points/s);
  const riskHref = await page.getByRole('link', { name: 'Examiner la prévision' }).last().getAttribute('href');
  assert.match(riskHref, /series=s2/);
  await page.evaluate((href) => { location.hash = href; return window.forecasts.view(); }, riskHref);
  assert.equal(await page.locator('#forecast-environment').inputValue(), 'dev');
  assert.equal(await page.locator('#forecast-series').inputValue(), 's2');
  await load('below');
  assert.equal(await page.locator('.forecast-threshold-line').count(), 1);
  assert.equal(await page.locator('.forecast-breach-point').count(), 1);
  await load('breach-mismatch');
  assert.equal(await page.locator('.forecast-threshold-line').count(), 0);
  assert.match(await page.locator('body').innerText(), /Seuil non superposé/);
  await load('dashboard-unknown'); await page.evaluate(() => window.forecasts.dashboard());
  assert.match(await page.locator('#forecast-dashboard-content').textContent(), /Qualité : non mesurée/);
  await load('breach-error'); await page.evaluate(() => window.forecasts.dashboard());
  assert.match(await page.locator('#forecast-dashboard-content').innerText(), /Lecture refusée/);
  assert.doesNotMatch(await page.locator('#forecast-dashboard-content').innerText(), /Aucun dépassement/);
  await load('unavailable'); assert.match(await page.locator('body').innerText(), /Outil absent/);
  await load('no-provenance');
  assert.match(await page.locator('body').innerText(), /Provenance non communiquée/);
  assert.equal(await page.getByRole('link', { name: 'Topic : orders', exact: true }).count(), 0);
  await load('resource-mismatch');
  assert.match(await page.locator('body').innerText(), /Provenance non vérifiée/);
  assert.equal(await page.getByRole('link', { name: 'Topic : orders', exact: true }).count(), 0);
  await load('empty'); assert.match(await page.locator('body').innerText(), /Aucune métrique autorisée/);
  await load('http-error'); assert.equal(await page.getByRole('button', { name: 'Réessayer' }).count(), 1);
  await load('breach'); await page.evaluate(() => window.forecasts.dashboard());
  await page.setViewportSize({ width: 390, height: 844 });
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), 'La vue mobile déborde');
  if (process.env.FORECAST_SCREENSHOT) await page.screenshot({ path: process.env.FORECAST_SCREENSHOT, fullPage: true });
  await page.clock.install();
  const initialReads = metricReads;
  await page.clock.fastForward(60_000);
  assert.equal(metricReads, initialReads, 'Actualisation désactivée par défaut');
  await page.locator('#forecast-auto-refresh').check();
  await page.clock.fastForward(60_000);
  await page.waitForFunction(() => document.querySelector('#forecast-refresh-status').textContent.includes('dernière lecture :') && !document.querySelector('#forecast-content').textContent.includes('Lecture'));
  assert.equal(metricReads, initialReads + 1, 'Un cycle par minute');
  await page.evaluate(() => window.forecasts.setActive(false));
  await page.clock.fastForward(120_000);
  assert.equal(metricReads, initialReads + 1, 'Vue quittée : aucune lecture');
  await page.evaluate(() => { window.forecasts.setActive(true); Object.defineProperty(document, 'hidden', { configurable: true, get: () => true }); document.dispatchEvent(new Event('visibilitychange')); });
  await page.clock.fastForward(120_000);
  assert.equal(metricReads, initialReads + 1, 'Onglet masqué : aucune lecture');
  await page.evaluate(() => { Object.defineProperty(document, 'hidden', { configurable: true, get: () => false }); document.dispatchEvent(new Event('visibilitychange')); });
  await page.clock.fastForward(60_000);
  await page.waitForFunction(() => !document.querySelector('#forecast-content').textContent.includes('Lecture'));
  assert.equal(metricReads, initialReads + 2, 'Onglet visible : reprise au prochain intervalle');
  await page.evaluate(async () => { const core = await import('/assets/core.js'); core.credentials.set('new-key'); });
  assert.equal(await page.locator('#forecast-content').innerText(), '');
  assert.equal(await page.locator('#forecast-dashboard-content').innerText(), '');
  assert.equal(await page.locator('#forecast-auto-refresh').isChecked(), false);
  const afterCredentialChange = metricReads;
  await page.clock.fastForward(120_000);
  assert.equal(metricReads, afterCredentialChange, 'Changement de jeton : actualisation arrêtée');
  assert.deepEqual(errors, []);
  console.log('✓ Prévisions : contrat, environnements, valeurs manquantes, fallback, péremption, provenance, XSS, erreurs, mobile et changement de jeton');
} finally { await browser.close(); await new Promise((resolve) => server.close(resolve)); }
