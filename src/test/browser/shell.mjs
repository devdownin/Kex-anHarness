// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Shell de supervision (lot 1 de la refonte) : navigation en trois groupes, plage et périmètre dans
// l'adresse, panneau contextuel non modal, bascule d'actualisation, titre lisible dans la barre et
// bloc « Investigations » du Centre d'opérations.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/shell.mjs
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

async function open(viewport, view, { before } = {}) {
  const context = await browser.newContext({ viewport });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  if (before) await before(page);
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  return { context, page };
}

const desktop = { width: 1440, height: 900 };

await check('la navigation se lit en trois groupes, supervision d’abord, sans la conversation en pilotage', async () => {
  const { context, page } = await open(desktop, 'overview');
  const sections = await page.$$eval('.rail nav .nav-section', (nodes) => nodes.map((node) => node.textContent.trim()));
  assert.deepEqual(sections, ['Supervision', 'Analyse & action', 'Système']);
  const first = await page.$$eval('.rail nav .nav-item[data-view]', (nodes) => nodes.slice(0, 3).map((node) => node.dataset.view));
  assert.deepEqual(first, ['overview', 'processes', 'integrations']);
  assert.doesNotMatch(await page.locator('.nav-item[data-view="chat"]').getAttribute('class'), /nav-primary/,
    'la conversation ne doit pas être une entrée de pilotage');
  await context.close();
});

await check('ouvert à froid, Audit montre le processus filtré avant même de connaître la liste des processus', async () => {
  // La liste des processus vient de la vue d'ensemble : la retenir simule l'ordre d'un rechargement
  // d'Audit, où elle n'arrive pas avant que le sélecteur soit lu.
  let release;
  const held = new Promise((resolve) => { release = resolve; });
  const { context, page } = await open(desktop, 'audit', { before: async (p) => {
    await p.addInitScript(() => localStorage.setItem('kex.agent.operator-context',
      JSON.stringify({ process: 'order-integration', period: '7d' })));
    await p.route('**/api/agent/supervision/overview', async (route) => { await held; await route.fallback(); });
  } });
  await page.locator('#view-audit:not([hidden])').waitFor();
  assert.equal(await page.inputValue('#context-process'), 'order-integration', 'un filtre actif se lisait « Tous »');
  release();
  // Le vrai nom remplace l'identifiant dès que les processus sont lus, sans doublon.
  await page.goto(`${BASE}/#/incidents`);
  await page.waitForFunction(() => [...document.querySelectorAll('#context-process option')]
    .some((option) => option.value === 'order-integration' && option.textContent === 'Order Integration'));
  assert.equal(await page.locator('#context-process option[value="order-integration"]').count(), 1);
  await context.close();
});

await check('« À traiter » reste servie et désigne le Centre d’opérations comme entrée courante', async () => {
  const { context, page } = await open(desktop, 'attention');
  await page.locator('#view-attention:not([hidden])').waitFor();
  assert.equal(await page.locator('.nav-item[aria-current="page"]').getAttribute('data-view'), 'overview');
  await context.close();
});

await check('un lien porteur de la période et du périmètre restitue la même vue filtrée', async () => {
  const { context, page } = await open(desktop, 'decisions?periode=6h&perimetre=order-integration');
  await page.locator('#view-decisions:not([hidden])').waitFor();
  assert.equal(await page.inputValue('#context-period'), '6h');
  await page.waitForFunction(() => document.querySelector('#context-process').value === 'order-integration');
  // Le contexte imposé par le lien devient le contexte mémorisé.
  const stored = await page.evaluate(() => JSON.parse(localStorage.getItem('kex.agent.operator-context')));
  assert.equal(stored.period, '6h');
  // Changer la période réécrit l'adresse ; revenir au défaut efface le paramètre.
  await page.selectOption('#context-period', '1h');
  assert.match(page.url(), /periode=1h/);
  await page.click('#context-reset');
  await page.waitForFunction(() => !location.hash.includes('periode=') && !location.hash.includes('perimetre='));
  // Une vue qui ne lit pas le contexte n'en reçoit pas dans son adresse.
  await page.selectOption('#context-period', '7d');
  await page.goto(`${BASE}/#/integrations`, { waitUntil: 'domcontentloaded' });
  await page.locator('#view-integrations:not([hidden])').waitFor();
  assert.doesNotMatch(page.url(), /periode=/);
  await page.evaluate(() => localStorage.removeItem('kex.agent.operator-context'));
  await context.close();
});

await check('le panneau contextuel s’ancre sur la vue, survit au rechargement et rend le focus', async () => {
  const { context, page } = await open(desktop, 'decisions');
  await page.evaluate(() => localStorage.removeItem('kex.agent.context-panel'));
  const trigger = page.locator('#open-context-panel');
  await trigger.click();
  assert.equal(await trigger.getAttribute('aria-expanded'), 'true');
  const anchor = await page.textContent('#context-panel-anchor');
  assert.match(anchor, /^Décisions & approbations · tous les processus · 24 h$/);
  // Non modal : la vue reste dans le parcours clavier.
  assert.equal(await page.locator('main').getAttribute('inert'), null);
  // Poussé à partir de 1440 px : le contenu ne passe pas sous le panneau.
  const [panel, main] = await Promise.all([page.locator('#context-panel').boundingBox(), page.locator('main').boundingBox()]);
  assert.ok(main.x + main.width <= panel.x + 1, 'le panneau recouvre la vue à 1440 px');
  // Il se pose sous la barre du haut : « Exécuter maintenant » et Réglages restent cliquables.
  const topbar = await page.locator('.topbar').boundingBox();
  assert.ok(panel.y >= topbar.y + topbar.height, 'le panneau recouvre la barre du haut');
  // Uniquement des gestes de lecture ou de navigation.
  const actions = await page.$$eval('#context-panel-actions li > *', (nodes) => nodes.map((node) => node.textContent));
  assert.ok(actions.includes('Interroger l’agent sur ce contexte') && actions.includes('Actualiser la vue'));
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.locator('#context-panel:not([hidden])').waitFor();
  await page.locator('#context-panel-close').focus();
  await page.keyboard.press('Escape');
  assert.equal(await page.locator('#context-panel').isHidden(), true);
  assert.equal(await page.evaluate(() => document.activeElement?.id), 'open-context-panel');
  await context.close();
});

await check('la bascule d’actualisation et la préférence de Paramètres disent la même chose', async () => {
  const { context, page } = await open(desktop, 'settings');
  await page.evaluate(() => localStorage.removeItem('kex.agent.auto-refresh'));
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  const toggle = page.locator('#auto-refresh-toggle');
  assert.equal(await toggle.getAttribute('aria-pressed'), 'true');
  await toggle.click();
  assert.equal(await toggle.getAttribute('aria-pressed'), 'false');
  assert.equal(await page.isChecked('#preference-auto-refresh'), false);
  await page.click('#preference-auto-refresh');
  assert.equal(await toggle.getAttribute('aria-pressed'), 'true');
  await context.close();
});

await check('mouvement réduit du système : l’actualisation automatique part éteinte', async () => {
  const context = await browser.newContext({ viewport: desktop, reducedMotion: 'reduce' });
  const page = await context.newPage();
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  assert.equal(await page.locator('#auto-refresh-toggle').getAttribute('aria-pressed'), 'false');
  await context.close();
});

await check('la barre du haut laisse le titre de la vue lisible de 1024 à 1920 px', async () => {
  for (const width of [1024, 1280, 1440, 1920]) {
    const { context, page } = await open({ width, height: 900 }, 'decisions');
    await page.locator('#view-decisions:not([hidden])').waitFor();
    const [crumb, topbar] = await Promise.all([page.locator('#crumb').boundingBox(), page.locator('.topbar').boundingBox()]);
    assert.ok(crumb.width >= 100, `${width} px : titre réduit à ${Math.round(crumb.width)} px`);
    assert.ok(topbar.x + topbar.width <= width, `${width} px : la barre déborde`);
    await context.close();
  }
});

await check('sans cycle exécuté, ni « 0 alerte » ni « aucune anomalie » : rien n’a été cherché', async () => {
  const { context, page } = await open(desktop, 'overview', { before: async (page) => {
    await page.route('**/api/agent/supervision/overview', async (route) => {
      const response = await route.fetch();
      const body = await response.json();
      await route.fulfill({ response, json: { ...body, anomaliesDetected: 0, lastCycle: null,
        agent: { ...body.agent, lastCycleAt: null } } });
    });
  } });
  await page.locator('#kpis .kpi').first().waitFor();
  const alerts = page.locator('#kpis .kpi[data-kind="alerts"]');
  assert.equal(await alerts.locator('.kpi-value').innerText(), 'Non mesuré');
  assert.match(await alerts.innerText(), /aucun cycle exécuté/);
  const brief = await page.locator('#agent-brief').innerText();
  assert.doesNotMatch(brief, /aucune anomalie active|Aucune intervention humaine/);
  assert.match(brief, /Aucun cycle exécuté/);
  await context.close();
});

const now = new Date().toISOString();
const row = (id, state, updated = now) => ({ id, state, alert_name: id, source: 'test', created_at: updated, updated_at: updated,
  tool_calls: 1, tokens: 10, budget: null, hypotheses: 0, diagnosis: null });

await check('Centre d’opérations : les investigations se comptent par état, les ouvertes hors période', async () => {
  const rows = [row('INV-1', 'INVESTIGATING', '2020-01-01T00:00:00Z'), row('INV-2', 'CONFIRMING'), row('INV-3', 'CLOSED', '2020-01-01T00:00:00Z')];
  const { context, page } = await open(desktop, 'overview', { before: async (page) => {
    // La déclaration de fonction est lue une fois par jeton : elle doit précéder le chargement.
    await page.route('**/api/agent/whoami', async (route) => {
      const response = await route.fetch();
      const body = await response.json();
      await route.fulfill({ response, json: { ...body, features: { ...body.features, investigations: true } } });
    });
    await page.route('**/api/agent/investigations', (route) => route.fulfill({ json: rows }));
  } });
  const block = page.locator('#overview-investigations');
  await block.locator('.investigation-summary').waitFor();
  const text = await block.innerText();
  assert.match(text, /2\s+ouvertes/);
  assert.match(text, /1 attend un humain/);
  assert.doesNotMatch(text, /terminée/, 'une close hors période ne compte pas');
  assert.equal(await block.locator('a[href="#/investigations"]').count(), 2);
  await context.close();
});

await check('Centre d’opérations : un moteur éteint se dit éteint, pas en panne', async () => {
  const { context, page } = await open(desktop, 'overview', { before: async (page) => {
    await page.route('**/api/agent/whoami', async (route) => {
      const response = await route.fetch();
      const body = await response.json();
      await route.fulfill({ response, json: { ...body, features: { ...body.features, investigations: false } } });
    });
  } });
  // Replié dans « Non activé ici » plutôt qu'un bloc entier qui repousse la situation réelle.
  const inactive = page.locator('#overview-inactive');
  await inactive.waitFor();
  assert.match(await inactive.innerText(), /Non activé ici : Investigations automatiques/);
  assert.match(await inactive.textContent(), /kex\.agent\.investigation\.enabled/);
  assert.equal(await page.locator('[data-dashboard-block="investigations"]').isVisible(), false);
  assert.equal(await page.locator('#overview-investigations [data-error-state]').count(), 0, 'éteint n’est pas en panne');
  await context.close();
});

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.log(`\n${problems.length} échec(s) :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log('\nShell vérifié.');
