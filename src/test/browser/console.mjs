// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// La console au navigateur, en CI. La suite Java sert des fichiers et vérifie que les chemins
// d'API qu'ils citent existent ; elle n'exécute pas une ligne de JavaScript. Chaque cas ci-dessous
// verrouille un défaut réellement rencontré, trouvé à la main faute de ce script.
//
//   PLAYWRIGHT_MODULE=… node src/test/browser/console.mjs
//
// Playwright n'est pas une dépendance du projet : il est installé par le job de CI, hors de
// l'arborescence, et son chemin arrive par PLAYWRIGHT_MODULE. Ajouter un package.json ferait
// vivre une seconde chaîne de construction pour un seul fichier.

import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { throttle, throttleFactor } from './throttle.mjs';

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');

const BASE = process.env.KEX_AGENT_URL ?? 'http://localhost:8081';
const TOKEN = process.env.KEX_AGENT_API_KEY ?? 'ci-secret';
const GATEWAY_PORT = Number(process.env.KEX_GATEWAY_PORT ?? 8098);

// Une passerelle réduite à /models : le tri numérique et l'état « non annoncé » ont besoin d'un
// catalogue, et la CI n'appelle aucun tiers.
// Validé avant tout le reste : une valeur invalide arrête le script au lieu de le laisser tourner à
// vitesse normale en se disant ralenti.
throttleFactor();

// Découpage d'un vrai tokenizer : l'espace d'un mot est en tête du jeton suivant. Seule une question
// porteuse de SPACED_MARKER obtient cette réponse en flux ; tout le reste garde la réponse d'avant.
const SPACED_MARKER = '[espaces-de-bout-en-bout]';
const SPACED_TOKENS = ['Bonjour', ',', ' voici', ' le', ' classement', ' :', '\n\n', '| Rang', ' |', ' Topic', ' |\n',
  '|---', '|---|\n', '| 1', ' |', ' demo', '.app', '.topic', ' |\n', '\n', 'Le', ' topic', ' **', 'demo', '.app', '.topic', '**',
  ' domine', ',', ' suivi', ' de', ' `orders`', '.'];

function streamSpacedAnswer(response) {
  const chunk = (delta, finish = null) => `data: ${JSON.stringify({ id: 'e2e', object: 'chat.completion.chunk',
    created: 1, model: 'e2e', choices: [{ index: 0, delta, finish_reason: finish }] })}\n\n`;
  response.writeHead(200, { 'Content-Type': 'text/event-stream' });
  response.write(chunk({ role: 'assistant', content: '' }));
  for (const token of SPACED_TOKENS) response.write(chunk({ content: token }));
  response.write(chunk({}, 'stop'));
  response.end('data: [DONE]\n\n');
}

const gateway = createServer((request, response) => {
  if (request.method === 'POST' && request.url.includes('chat/completions')) {
    let body = '';
    request.on('data', (part) => { body += part; });
    request.on('end', () => {
      if (body.includes(SPACED_MARKER)) return streamSpacedAnswer(response);
      response.writeHead(500, { 'Content-Type': 'application/json' });
      response.end(JSON.stringify({ error: { message: 'passerelle de test : aucune réponse prévue' } }));
    });
    return;
  }
  response.writeHead(200, { 'Content-Type': 'application/json' });
  response.end(JSON.stringify({ data: [
    { id: 'a/petit', context_length: 8192, supported_parameters: ['tools'] },
    { id: 'b/grand', context_length: 400000, supported_parameters: ['temperature'] },
    { id: 'c/moyen', context_length: 200000, supported_parameters: ['tools'] },
    { id: 'd/muet' },
  ] }));
}).listen(GATEWAY_PORT, '127.0.0.1');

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

/** Un réglage du chat, rangé dans le menu « Options » : posé sans l'ouvrir. */
const setSwitch = (page, selector, on) => page.locator(selector).evaluate((input, wanted) => {
  if (input.checked !== wanted) input.click();
}, on);

const browser = await chromium.launch();
const context = await browser.newContext({ viewport: { width: 1280, height: 1000 } });
const page = await context.newPage();
page.setDefaultTimeout(10000);
page.setDefaultNavigationTimeout(10000);
const slowdown = await throttle(context, page);
if (slowdown > 1) console.log(`Processeur ralenti ×${slowdown} (KEX_CPU_THROTTLE).`);

/**
 * Ouvre une vue en forçant son chargement. `route()` ne recharge une vue que si elle diffère de la
 * dernière affichée, et lit `location.hash` au moment où son gestionnaire tourne, pas celui de la
 * navigation qui l'a provoqué. Deux `page.goto` de suite — `#/overview` puis la vue visée — se
 * terminent parfois avant que Chromium ne distribue le premier `hashchange` : les deux événements
 * lisent alors le hash final, trouvent la vue déjà affichée et ne rechargent rien. La grille garde
 * les données du cas précédent, et le cas attend jusqu'à son délai un nom d'outil qui n'arrive pas.
 * Sous un processeur ralenti ×8, 7 cas sur 15 échouaient ainsi ; attendre que la vue intermédiaire
 * soit réellement affichée avant de repartir rend l'enchaînement déterministe.
 */
async function reopen(view) {
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('#view-overview:not([hidden])');
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector(`#view-${view.split('?')[0]}:not([hidden])`);
}

/** Une page sans l'état laissé par les cas précédents, pour ceux qui simulent un cycle. */
async function freshPage() {
  const fresh = await browser.newContext({ viewport: { width: 1280, height: 1000 } });
  const page = await fresh.newPage();
  page.setDefaultTimeout(10000);
  await throttle(fresh, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  return { context: fresh, page };
}

// Une exception non rattrapée ne casse rien de visible : l'écran reste affiché, figé sur des
// données périmées. C'est exactement le mensonge que le reste de la console s'attache à éviter.
const scriptErrors = [];
page.on('pageerror', (error) => scriptErrors.push(String(error)));
page.on('console', (message) => {
  if (message.type() !== 'error' || expected(message)) return;
  scriptErrors.push(`${message.text()} — ${message.location().url}`);
});

/**
 * Des échecs de requête sont attendus et déjà traités par la console, donc pas des défauts :
 * le `401` avant la saisie du jeton, le `404` d'une métrique qu'aucun appel n'a encore créée — la
 * vue Intégrations l'affiche « — », comme le veut la règle « une mesure absente n'est pas zéro » —, et
 * le `404` de la base de connaissance quand `kex.agent.knowledge.enabled` vaut false, comme dans ce
 * job : `knowledge.js` l'affiche calmement comme désactivée, mais le navigateur journalise quand
 * même l'échec réseau sous-jacent. Le filtrer ici garde le reste du garde-fou utile.
 */
function expected(message) {
  return message.text().includes('401')
    || (message.text().includes('404') && message.location().url.includes('/actuator/metrics/'))
    || (message.text().includes('404') && message.location().url.includes('/api/agent/knowledge'))
    || (message.text().includes('404') && message.location().url.includes('/api/agent/automations'))
    // The generic browser job deliberately runs with the embedded MCP server disabled. Its
    // configuration probe therefore returns 404; dedicated MCP browser coverage exercises it enabled.
    || (message.text().includes('404') && message.location().url.includes('/api/agent/mcp-server'))
    // Sans allowlist d'outils, le rejeu d'une compétence est éteint et répond 409 : le test du
    // bouton Rejouer le provoque exprès pour vérifier le corps envoyé.
    || (message.text().includes('409') && /\/api\/agent\/skills\/[^/]+\/probe$/.test(message.location().url));
}

/** Le strict nécessaire pour que decisionRow() (supervision.js) rende une carte sélectionnable. */
function decisionStub(id) {
  return {
    id, cycleId: 'cycle-1', anomalyId: 'a1', processId: 'order-integration',
    processName: 'Order Integration', capability: 'RESTART_CONSUMER', objective: 'objectif',
    context: 'contexte', action: `Redémarrer ${id}`, observations: [], estimatedImpact: 'Faible',
    confidence: 0.9, status: 'PENDING_APPROVAL', result: null, policyVersion: 'policy-v1',
    correlationId: 'corr', decidedBy: null, decidedAt: new Date().toISOString(),
    resolvedAt: null, expiresAt: new Date(Date.now() + 1800000).toISOString(),
  };
}

/** Le strict nécessaire pour que trendGroup() (supervision.js) ait de quoi tracer une tendance. */
function cycleStub(id, anomaliesDetected) {
  const now = new Date().toISOString();
  return {
    id, startedAt: now, finishedAt: now, processesAnalysed: 2, anomaliesDetected,
    decisionsTaken: 0, actionsExecuted: 0, events: [], failure: null,
  };
}

/** Le strict nécessaire pour que overview() (supervision.js) rende la vue d'ensemble. */
function overviewStub(overrides = {}) {
  const now = new Date().toISOString();
  return {
    agent: {
      state: 'OPERATIONAL', mode: 'SUPERVISED', paused: false, cycleInProgress: false,
      lastCycleAt: now, lastCycleId: 'c1', staleSince: null, policyVersion: 'policy-v1',
      confidenceThreshold: 0.85, stateReason: null, circuitBreakers: [],
    },
    processesMonitored: 1, processesOk: 0, processesWarning: 1, processesError: 0, processesUnknown: 0,
    anomaliesDetected: 0, pendingApprovals: 0,
    processes: [{
      processId: 'order-integration', name: 'Order Integration', state: 'WARNING', lastRun: now,
      durationMillis: 1200, delayMillis: 90000, note: 'Retard', coverage: { complete: true, stopReason: 'EXHAUSTED' },
    }],
    alerts: [], pending: [], lastCycle: null, maintenance: [], incidents: [],
    ...overrides,
  };
}

// Seed credentials before loading the application so core.js initializes its in-memory token
// from sessionStorage. Mutating sessionStorage after module evaluation leaves memoryKey empty.
await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
await page.goto(`${BASE}/#/settings`, { waitUntil: 'domcontentloaded' });
// Native dialog behavior is outside this suite; keep it from intercepting application controls.
await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });

await check('l’écran courant se recharge après la saisie du jeton', async () => {
  // Défaut : route() ne rechargeait pas la vue inchangée, et Configuration — exclue du sondage de
  // fond parce qu'elle porte un formulaire — restait sur « Jeton refusé » jusqu'à ce qu'on navigue.
  await page.waitForSelector('#llm-config dl.definition', { timeout: 10000 });
});

await check('un agent qui n’a rien analysé n’est pas OPÉRATIONNEL', async () => {
  // Défaut : l'état ne regardait que les cycles, donc une instance qui n'avait jamais rien mesuré
  // affichait un vert au-dessus d'un bandeau disant « Aucune analyse exécutée ».
  assert.equal(await page.$eval('#agent-status', (node) => node.dataset.state), 'UNKNOWN');
  assert.equal(await page.$eval('#agent-status-label', (node) => node.innerText), 'EN ATTENTE D’ANALYSE');
  assert.match(await page.$eval('#freshness', (node) => node.innerText), /Aucune analyse/);
});

await check('le titre de la page suit la vue', async () => {
  assert.match(await page.title(), /^Paramètres — /);
  assert.equal(await page.$eval('#announcer', (node) => node.textContent), 'Paramètres');
});

await check('la palette de commandes regroupe navigation, actions et MCP, et gère aria-activedescendant', async () => {
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  await page.click('#open-command');
  await page.fill('#command-query', 'tâches');
  await page.waitForSelector('#command-results .command-result');
  assert.match(await page.$eval('#command-results', (node) => node.innerText), /Tâches/);
  await page.fill('#command-query', 'mcp');
  await page.waitForSelector('#command-results .command-result');
  const text = await page.$eval('#command-results', (node) => node.innerText);
  assert.match(text, /Connexions MCP/);
  assert.match(text, /Serveur MCP Argos Supervisor/);
  const firstActive = await page.$eval('#command-query', (node) => node.getAttribute('aria-activedescendant'));
  assert.equal(firstActive, 'command-option-0');
  await page.keyboard.press('ArrowDown');
  const secondActive = await page.$eval('#command-query', (node) => node.getAttribute('aria-activedescendant'));
  assert.equal(secondActive, 'command-option-1');
  assert.equal(await page.$eval('#command-option-1', (node) => node.getAttribute('aria-selected')), 'true');
  await page.keyboard.press('Escape');
  await page.waitForSelector('dialog#command-palette', { state: 'hidden' });
});

await check('le menu Réglages se ferme sur Escape (avec restitution du focus) et au clic extérieur', async () => {
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  const summary = page.locator('.action-menu > summary').first();
  await summary.click();
  await page.waitForSelector('.action-menu[open]');
  await page.keyboard.press('Escape');
  assert.equal(await page.locator('.action-menu').first().getAttribute('open'), null);
  assert.equal(await page.evaluate(() => document.activeElement === document.querySelector('.action-menu > summary')), true);
  await summary.click();
  await page.waitForSelector('.action-menu[open]');
  await page.locator('#crumb').click();
  assert.equal(await page.locator('.action-menu').first().getAttribute('open'), null);
});

await check('la navigation latérale se replie, reste découvrable et mémorise son état', async () => {
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  await page.evaluate(() => localStorage.removeItem('kex.agent.rail'));
  await page.reload({ waitUntil: 'domcontentloaded' });

  assert.equal(await page.$eval('html', (node) => node.dataset.rail), 'expanded');
  const labels = await page.$$eval('.nav-item', (nodes) => nodes.map((node) => ({
    aria: node.getAttribute('aria-label'), title: node.getAttribute('title'),
  })));
  assert.ok(labels.every((item) => item.aria && item.title === item.aria),
    'chaque icône du rail doit conserver un tooltip lisible quand les libellés sont masqués');

  await page.click('#rail-toggle');
  assert.equal(await page.$eval('html', (node) => node.dataset.rail), 'collapsed');
  assert.ok(await page.$eval('.rail', (node) => node.getBoundingClientRect().width) < 90,
    'le rail replié doit libérer réellement de la largeur');
  assert.equal(await page.evaluate(() => localStorage.getItem('kex.agent.rail')), 'collapsed');

  await page.reload({ waitUntil: 'domcontentloaded' });
  assert.equal(await page.$eval('html', (node) => node.dataset.rail), 'collapsed',
    'le choix doit survivre au rechargement');
  await page.click('#rail-toggle');
  assert.equal(await page.$eval('html', (node) => node.dataset.rail), 'expanded');

  await page.goto(`${BASE}/#/settings`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
});

await check('le catalogue de la passerelle se trie, les valeurs absentes restant en bas',
  async () => {
    await page.click('#open-llm-models');
    await page.waitForSelector('#drawer table.grid tbody tr');
    const contexts = () => page.$$eval('#drawer table.grid tbody tr',
      (rows) => rows.map((row) => row.cells[1].dataset.sort ?? ''));

    await page.click('#drawer table.grid thead th:nth-child(2) button.sort');
    assert.deepEqual(await contexts(), ['8192', '200000', '400000', ''], 'ordre croissant');
    assert.equal(
      await page.$eval('#drawer table.grid thead th:nth-child(2)', (n) => n.getAttribute('aria-sort')),
      'ascending');

    await page.click('#drawer table.grid thead th:nth-child(2) button.sort');
    // La case vide reste en bas : la remonter la présenterait comme la plus grande valeur.
    assert.deepEqual(await contexts(), ['400000', '200000', '8192', ''], 'ordre décroissant');
  });

await check('un support d’outils non annoncé n’est pas affiché comme absent', async () => {
  const tags = await page.$$eval('#drawer table.grid tbody tr',
    (rows) => rows.map((row) => row.cells[2].innerText.replace(/\s+/g, ' ').trim()));
  assert.ok(tags.some((tag) => tag.includes('Non annoncé')), `attendu « Non annoncé » parmi ${tags}`);
});

await check('le panneau retient le focus et la coque devient inerte', async () => {
  // Défaut : Tab sortait par-derrière, sur un panneau qui porte « Approuver » et « Refuser ».
  assert.ok(await page.$eval('main', (node) => node.hasAttribute('inert')), 'main inerte');
  assert.ok(await page.$eval('.rail', (node) => node.hasAttribute('inert')), 'rail inerte');
  for (let i = 0; i < 6; i += 1) await page.keyboard.press('Tab');
  assert.ok(await page.evaluate(() => document.querySelector('#drawer').contains(document.activeElement)),
    'le focus est resté dans le panneau');
});

await check('le bouton Retour referme le panneau', async () => {
  await page.goBack();
  await page.waitForTimeout(300);
  assert.ok(await page.$eval('#drawer', (node) => node.hidden), 'panneau fermé');
  assert.ok(!(await page.$eval('main', (node) => node.hasAttribute('inert'))), 'coque rendue au clavier');
});

await check('l’état d’écran voyage dans l’URL et survit au rechargement', async () => {
  await page.goto(`${BASE}/#/processes?etat=UNKNOWN&q=order`);
  await page.waitForSelector('#processes-table table.grid tbody tr');
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForSelector('#processes-table table.grid tbody tr');
  assert.match(page.url(), /#\/processes\?etat=UNKNOWN&q=order/);
  const rows = await page.$$eval('#processes-table table.grid tbody tr', (list) => list.length);
  assert.equal(rows, 1, 'le filtre est réappliqué après rechargement');
});

await check('un panneau de supervision se rouvre depuis son adresse', async () => {
  // Les panneaux sont enregistrés dans un registre partagé : sans ce cas, un module qui ajoute le
  // sien peut fermer ceux des autres par ignorance, ce qui est arrivé.
  await page.click('#processes-table table.grid tbody tr');
  await page.waitForSelector('#drawer:not([hidden])');
  assert.match(page.url(), /processus=order-integration/);

  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForSelector('#drawer:not([hidden])', { timeout: 10000 });
  assert.match(await page.$eval('#drawer-title', (node) => node.textContent), /Order Integration/);
  const contextualActions = (await page.locator('#drawer .context-actions-standard button').allTextContents())
    .map((text) => text.trim());
  assert.deepEqual(contextualActions.slice(-3), ['Interroger l’agent', 'Voir l’audit', 'Copier le lien']);

  await page.keyboard.press('Escape');
  // `state: 'attached'` : un élément porteur de `hidden` n'est jamais « visible », et l'attente
  // par défaut de Playwright expirerait sur un panneau pourtant bien refermé.
  await page.waitForSelector('#drawer[hidden]', { state: 'attached' });
  // Fermer efface le paramètre, sinon le rechargement suivant rouvrirait le panneau.
  assert.doesNotMatch(page.url(), /processus=/);
});

await check('le cockpit relie incident, preuves et chat contextuel sans changer de vue', async () => {
  const now = new Date().toISOString();
  const chatRequests = [];
  let overviewRequests = 0;
  let signalRefresh;
  const refreshed = new Promise((resolve) => { signalRefresh = resolve; });
  const alert = {
    id: 'order-lag', processId: 'order-integration', processName: 'Order Integration',
    title: 'Retard de consommation', severity: 'ERROR', occurrences: 3,
    firstSeenAt: new Date(Date.now() - 600000).toISOString(), lastSeenAt: now,
    observations: [{ label: 'consumerLag', value: '4200' }],
    analysis: 'Le retard progresse.', probableCause: 'Consumer ralenti', confidence: 0.91,
    recommendation: 'Inspecter le consumer', capability: 'RESTART_CONSUMER', pendingDecisionId: null,
    decisionIds: ['decision-related'],
  };
  await page.route('**/api/agent/supervision/overview', (route) => {
    overviewRequests += 1;
    if (overviewRequests > 1) signalRefresh();
    return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(overviewStub({
      anomaliesDetected: 1, alerts: [alert], incidents: [{
        cycleId: 'c1', detectedAt: now, processCount: 1, processNames: ['Order Integration'],
        severity: 'ERROR', titles: ['Retard de consommation'], alertIds: ['order-lag'],
      }],
      lastCycle: { ...cycleStub('c1', 1), events: [{ at: now, label: 'Analyse', detail: 'Retard confirmé' }] },
    })) });
  });
  await page.route('**/api/agent/supervision/decisions', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify([
      { ...decisionStub('decision-related'), action: 'Décision réellement liée' },
      { ...decisionStub('decision-unrelated'), action: 'Décision étrangère au symptôme' },
    ]),
  }));
  await page.route('**/api/agent/chat/stream', async (route) => {
    const body = route.request().postDataJSON();
    chatRequests.push(body);
    const other = body.message.includes('Contexte B');
    await route.fulfill({
      status: 200, headers: { 'Content-Type': 'text/event-stream' }, body: [
        `event: conversation\ndata: ${other ? 'conv-context-b' : 'conv-incident'}\n\n`,
        `event: token\ndata: ${other ? 'Réponse B' : `Réponse incident ${chatRequests.length}`}\n\n`,
        'event: metadata\ndata: {"finishReason":"end_turn"}\n\n', 'event: done\ndata: \n\n',
      ].join(''),
    });
  });

  await page.goto(`${BASE}/#/incidents`, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('#incident-workspace .incident-detail');
  const sectionTitles = await page.$$eval('.incident-section > h3', (nodes) => nodes.map((node) => node.textContent));
  assert.deepEqual(sectionTitles, [
    'Chronologie',
    'Prochaine action recommandée',
    'Symptômes actifs',
    'Explorateur de preuves',
    'Décisions liées',
  ]);
  const decisionsText = await page.$eval('.incident-section:nth-of-type(5)', (node) => node.innerText);
  assert.match(decisionsText, /Décision réellement liée/);
  assert.doesNotMatch(decisionsText, /Décision étrangère/);
  await page.click('.evidence-node > summary');
  assert.match(await page.$eval('.evidence-body', (node) => node.innerText), /consumerLag : 4200/);

  await page.click('.incident-detail-head button.primary');
  await page.waitForSelector('#context-chat:not([hidden])');
  assert.match(await page.$eval('#context-chat-payload', (node) => node.textContent), /Retard de consommation/);
  assert.match(page.url(), /#\/incidents/);
  await page.fill('#context-chat-prompt', 'Pourquoi cet incident ?');
  await page.click('#context-chat-send');
  await page.waitForFunction(() => document.querySelector('#context-chat-transcript')
    .innerText.includes('Réponse incident'));
  assert.equal(chatRequests[0].conversationId, null, 'le premier échange démarre une conversation dédiée');
  assert.match(chatRequests[0].message, /Retard de consommation/, 'le contexte est réellement transmis');
  await page.click('#context-chat-close');

  await page.evaluate(() => dispatchEvent(new CustomEvent('kex:context-chat', { detail: {
    contextId: 'alert:context-b', title: 'Alerte B', context: 'Contexte B',
  } })));
  await page.fill('#context-chat-prompt', 'Question B');
  await page.click('#context-chat-send');
  await page.waitForFunction(() => document.querySelector('#context-chat-transcript').innerText.includes('Réponse B'));
  assert.equal(chatRequests[1].conversationId, null,
    'un autre contexte ne reprend pas la conversation de l’incident');
  await page.click('#context-chat-close');

  await page.click('.incident-detail-head button.primary');
  await page.waitForFunction(() => document.querySelector('#context-chat-transcript')
    .innerText.includes('Pourquoi cet incident'));
  await page.fill('#context-chat-prompt', 'Et maintenant ?');
  await page.click('#context-chat-send');
  await page.waitForFunction(() => document.querySelector('#context-chat-transcript')
    .innerText.includes('Réponse incident 3'));
  assert.equal(chatRequests[2].conversationId, 'conv-incident', 'le même incident reprend sa conversation');
  await page.click('#context-chat-close');

  await page.evaluate(() => dispatchEvent(new Event('online')));
  await Promise.race([
    refreshed,
    new Promise((_, reject) => setTimeout(() => reject(new Error('le cockpit ne s’est pas actualisé')), 3000)),
  ]);

  await page.click('.incident-detail-head button.primary');
  await page.click('#context-chat-full');
  await page.waitForSelector('#transcript .sent-context');
  assert.match(await page.$eval('#transcript .sent-context', (node) => node.textContent),
    /Incident.*Retard de consommation/s);

  await page.unroute('**/api/agent/supervision/overview');
  await page.unroute('**/api/agent/supervision/decisions');
  await page.unroute('**/api/agent/chat/stream');
});

await check('le bandeau hors ligne apparaît puis disparaît', async () => {
  assert.ok(await page.$eval('#offline', (node) => node.hidden), 'caché tant qu’on est en ligne');
  await context.setOffline(true);
  await page.evaluate(() => dispatchEvent(new Event('offline')));
  await page.waitForFunction(() => !document.querySelector('#offline').hidden, null, { timeout: 3000 });
  await context.setOffline(false);
  await page.evaluate(() => dispatchEvent(new Event('online')));
  await page.waitForFunction(() => document.querySelector('#offline').hidden, null, { timeout: 3000 });
});

await check('la vue Intégrations n’a qu’un bouton de rafraîchissement', async () => {
  // Défaut : chaque panneau ajouté à cette vue arrivait avec le sien — trois pour un même geste,
  // au-dessus d'un sondage de fond qui les rafraîchit déjà tous. Les autres vues n'en ont qu'un.
  await reopen('integrations');
  const refreshers = await page.$$eval('#view-integrations button',
    (nodes) => nodes.filter((node) => node.textContent.trim() === 'Actualiser').length);

  assert.equal(refreshers, 1);
  // Et il rafraîchit la vue entière, pas le seul panneau dans lequel il est posé.
  assert.match(await page.$eval('#refresh-tools', (node) => node.getAttribute('aria-label')),
    /intégrations/);
});

await check('le panneau Agents A2A rend les agents enregistrés dans Intégrations', async () => {
  await page.route('**/api/agent/a2a/agents', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify([{
      id: 'kex-remote',
      name: 'Argos Supervisor Remote',
      description: 'Diagnostic lecture seule',
      endpoint: 'https://kex-remote.example.com',
      origin: 'CONFIGURED',
      trustLevel: 'APPROVED_EXTERNAL',
      approved: true,
      enabled: true,
      allowedSkills: ['kex-diagnose'],
      hasBearerToken: true,
      protocolVersion: '1.0.1',
      skills: [{ id: 'kex-diagnose', name: 'Diagnostic', description: 'Lecture seule' }],
      circuitBreakerState: 'CLOSED',
    }]),
  }));
  await reopen('integrations?onglet=a2a');
  await page.waitForFunction(() => document.querySelector('#a2a-agents')?.innerText.includes('Argos Supervisor Remote'));
  const text = await page.$eval('#a2a-agents', (node) => node.innerText);
  assert.match(text, /Argos Supervisor Remote/);
  assert.match(text, /A2A 1\.0\.1/);
  assert.match(text, /Approuvé/);
  await page.unroute('**/api/agent/a2a/agents');
});

await check('le catalogue recommandé liste les entrées curatées et distingue celles qui exigent un jeton', async () => {
  // Statique côté serveur (McpRecommendedCatalog.ENTRIES) : aucune route à simuler, contrairement
  // à la découverte qui appelle un service tiers.
  await reopen('integrations?onglet=mcp');
  await page.waitForSelector('#mcp-catalog .card');
  const cards = await page.$$eval('#mcp-catalog .card', (nodes) => nodes.map((node) => ({
    title: node.querySelector('h3').textContent,
    requiresToken: Boolean(node.querySelector('.badge')),
  })));
  assert.deepEqual(cards, [
    { title: 'GitHub (lecture seule)', requiresToken: true },
    { title: 'Microsoft Learn', requiresToken: false },
    { title: 'Argos Explorer (Kafka)', requiresToken: true },
    { title: 'Argos Architect (architecture)', requiresToken: true },
    { title: 'Argos RAG (connaissance)', requiresToken: true },
  ]);
});

await check('le formulaire d’installation du catalogue n’affiche le champ jeton que si l’entrée l’exige, et installe sans lui sinon', async () => {
  await page.locator('#mcp-catalog .card', { hasText: 'GitHub (lecture seule)' })
    .getByRole('button', { name: 'Installer' }).click();
  await page.waitForSelector('dialog#install-catalog[open]');
  assert.equal(await page.$eval('#install-catalog-token-field', (node) => node.hidden), false);
  await page.click('#cancel-install-catalog');
  // Défaut possible : un <dialog> fermé devient display:none, donc invisible — waitForSelector sur
  // sa négation d'attribut ne se résoudrait jamais (voir docs/PIEGES.md, section Tests). { state: 'hidden' } le fait.
  await page.waitForSelector('dialog#install-catalog', { state: 'hidden' });

  // register() teste toujours une vraie poignée de main, même pour une connexion créée désactivée
  // (voir sa javadoc) : simulée ici pour ne jamais sortir vers learn.microsoft.com en CI.
  let installed = null;
  await page.route('**/api/agent/mcp/catalog/microsoft-learn/install', (route) => {
    installed = route.request().postDataJSON();
    return route.fulfill({
      status: 201, contentType: 'application/json',
      body: JSON.stringify({ connection: installed.connection, serverName: null, version: null,
        protocolVersion: null, initialized: false, circuitBreakerState: null, tools: [] }),
    });
  });
  await page.locator('#mcp-catalog .card', { hasText: 'Microsoft Learn' })
    .getByRole('button', { name: 'Installer' }).click();
  await page.waitForSelector('dialog#install-catalog[open]');
  assert.equal(await page.$eval('#install-catalog-token-field', (node) => node.hidden), true);
  await page.click('#submit-install-catalog');
  await page.waitForSelector('dialog#install-catalog', { state: 'hidden' });
  assert.equal(installed.connection, 'microsoft-learn');
  await page.unroute('**/api/agent/mcp/catalog/microsoft-learn/install');
});

await check('la carte d’un serveur MCP unique occupe toute la largeur du panneau', async () => {
  // Défaut : `.servers-grid` posait `repeat(auto-fill, minmax(320px, 1fr))`. Avec un seul serveur
  // connecté, auto-fill réserve quand même les colonnes vides à leur largeur minimale plutôt que
  // de les effacer — la carte restait étroite dans un coin, à côté d'un vide. auto-fit corrige :
  // sans MCP dans ce job (spring.ai.mcp.client.enabled=false), la réponse est simulée pour
  // exercer ce rendu précis, seul cas de cette suite à le faire.
  await page.route('**/api/agent/mcp/servers', (route) => route.fulfill({
    status: 200, contentType: 'application/json',
    body: JSON.stringify([{
      connection: 'kafka-explorer', serverName: 'kafka-explorer-mcp', version: '0.1.0',
      protocolVersion: '2025-11-25', initialized: true,
      tools: [{ name: 'kex_list_topics', description: 'Liste les topics.' }],
    }]),
  }));
  await reopen('integrations?onglet=mcp');
  await page.waitForSelector('#servers .server');

  const widths = await page.evaluate(() => ({
    grid: document.querySelector('#servers .servers-grid').getBoundingClientRect().width,
    card: document.querySelector('#servers .server').getBoundingClientRect().width,
  }));
  assert.ok(widths.card > widths.grid - 40,
    `la carte (${widths.card}px) doit remplir la grille (${widths.grid}px)`);
  await page.unroute('**/api/agent/mcp/servers');
});

await check('un serveur MCP en panne dit sa cause, dans sa fiche comme sous la réponse du chat', async () => {
  // Défaut : jeton refusé, serveur éteint et serveur muet se lisaient tous « Jamais joint », et le chat
  // répondait sans outils Kafka sans que rien ne le dise.
  const reason = 'accès refusé : le jeton est absent, erroné ou sans droit suffisant';
  await page.route('**/api/agent/mcp/servers', (route) => route.fulfill({ status: 200, contentType: 'application/json',
    body: JSON.stringify([{ connection: 'kafka-explorer', initialized: false, circuitBreakerState: 'CLOSED', tools: [],
      outage: { connection: 'kafka-explorer', cause: 'UNAUTHORIZED', message: reason, since: '2026-12-29T08:00:00Z' } }]) }));
  // La fiche relit le serveur à l'ouverture, connexion déclarée comprise. Son refus (503) est joué dans
  // mcp-services.mjs : ici il compterait comme une erreur du navigateur.
  await page.route('**/api/agent/mcp/servers/kafka-explorer/preview', (route) => route.fulfill({ status: 200, contentType: 'application/json',
    body: JSON.stringify({ connection: 'kafka-explorer', initialized: false, tools: [], retrievedAt: '2026-12-29T07:00:00Z',
      cached: true, stale: true, refreshError: 'Actualisation impossible. Le dernier catalogue est conservé.',
      outage: { connection: 'kafka-explorer', cause: 'UNAUTHORIZED', message: reason, since: '2026-12-29T08:00:00Z' } }) }));
  const stream = (down) => async (route) => route.fulfill({ status: 200, headers: { 'Content-Type': 'text/event-stream' },
    body: 'event: conversation\ndata: conv-panne\n\n'
      + (down ? `event: unavailable\ndata: ${JSON.stringify([{ connection: 'kafka-explorer', reason }])}\n\n` : '')
      + 'event: token\ndata: Réponse.\n\nevent: done\ndata: ok\n\n' });
  try {
    await reopen('integrations?onglet=mcp');
    await page.waitForSelector('#servers .server');
    const card = await page.locator('#servers .server').innerText();
    assert.match(card, /accès refusé/);
    assert.doesNotMatch(card, /Jamais joint/);
    await page.locator('#servers button', { hasText: 'Détails' }).click();
    await page.waitForFunction(() => document.querySelector('#drawer-body').textContent.includes('accès refusé'));
    assert.doesNotMatch(await page.textContent('#drawer-body'), /ne déclare aucun service/);
    await page.locator('#drawer-close').click();

    await page.goto(`${BASE}/#/chat`);
    await setSwitch(page, '#stream-mode', true);
    const ask = async (down) => {
      await page.unroute('**/api/agent/chat/stream');
      await page.route('**/api/agent/chat/stream', stream(down));
      const before = await page.locator('#transcript .turn-copy').count();
      await page.locator('#prompt').fill('Quels topics ?');
      await page.locator('#send').click();
      await page.waitForFunction((count) => document.querySelectorAll('#transcript .turn-copy').length > count, before);
    };
    await ask(true);
    assert.match(await page.locator('#transcript .outage-note').innerText(), /kafka-explorer indisponible : accès refusé/);
    await ask(true);
    assert.equal(await page.locator('#transcript .outage-note').count(), 1, 'la même panne ne se redit pas à chaque réponse');
    await ask(false);
    await ask(true);
    assert.equal(await page.locator('#transcript .outage-note').count(), 2, 'une panne revenue se redit');
  } finally {
    await page.unroute('**/api/agent/chat/stream');
    await page.unroute('**/api/agent/mcp/servers');
    await page.unroute('**/api/agent/mcp/servers/kafka-explorer/preview');
  }
});

await check('le diagnostic MCP distingue ajout, suppression et changement de schéma', async () => {
  const serversUrl = /\/api\/agent\/mcp\/servers$/;
  const runtimeServersUrl = /\/api\/agent\/mcp\/runtime-servers$/;
  const diagnosticsUrl = /\/api\/agent\/mcp\/servers\/runtime-demo\/diagnostics$/;
  let diagnosticRequested = false;
  const server = {
    connection: 'runtime-demo', serverName: 'demo-mcp', version: '1.0.0',
    protocolVersion: '2025-11-25', initialized: true,
    tools: [{ name: 'search_v2', description: 'Recherche.' }],
  };
  const runtime = {
    connection: 'runtime-demo', transport: 'HTTP', url: 'https://mcp.example.net', endpoint: '/mcp',
    command: null, args: [], headerNames: [], environmentNames: [], enabled: true, allowedTools: [],
    capabilityMappings: {}, hasBearerToken: false, secretRotatedAt: null,
  };
  await page.route(serversUrl, (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify([server]),
  }));
  await page.route(runtimeServersUrl, (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify([runtime]),
  }));
  await page.route(diagnosticsUrl, (route) => {
    diagnosticRequested = true;
    return route.fulfill({
      status: 200, contentType: 'application/json', body: JSON.stringify({
        connection: 'runtime-demo', transport: 'HTTP', enabled: true, connected: true, toolCount: 1,
        toolDiff: { comparedAt: new Date().toISOString(), added: ['search_v2'], removed: ['search'],
          schemaChanged: ['summarize'] },
        conflicts: [], capabilityMappings: {}, healthHistory: [],
      }),
    });
  });

  await reopen('integrations?onglet=mcp');
  await page.waitForSelector('#servers .server');
  await page.locator('#servers .server').getByRole('button', { name: 'Diagnostic', exact: true }).click();
  await page.waitForSelector('.mcp-diagnostics');
  assert.ok(diagnosticRequested, 'la requête de diagnostic doit viser le serveur sélectionné');
  const diff = await page.$eval('.mcp-tool-diff', (node) => node.innerText);
  assert.match(diff, /Ajoutés · 1[\s\S]*search_v2/);
  assert.match(diff, /Supprimés · 1[\s\S]*search/);
  assert.match(diff, /Schéma modifié · 1[\s\S]*summarize/);

  await page.unroute(serversUrl);
  await page.unroute(runtimeServersUrl);
  await page.unroute(diagnosticsUrl);
});

await check('la base de connaissance affiche un état désactivé sans le confondre avec une panne', async () => {
  await reopen('knowledge');
  // kex.agent.knowledge.enabled vaut false par défaut et la CI ne le change pas : la route répond
  // réellement 404 ici, sans simulation — le cas exact que le piège documenté (une route éteinte
  // n'est pas une panne) couvre.
  await page.waitForSelector('#knowledge-panel input[type=search]');
  await page.fill('#knowledge-panel input[type=search]', 'rétention');
  await page.click('#knowledge-panel button[type=submit]');
  await page.waitForFunction(() =>
    document.querySelector('#knowledge-panel').textContent.includes('désactivée'));
});

await check('la recherche affiche les passages renvoyés, et retirer un document le retire de l’écran', async () => {
  // Aucune liste exhaustive côté serveur : simulée pour exercer le rendu des résultats sans
  // dépendre d'un modèle d'embeddings réel, hors de portée de la CI.
  const matches = [{ id: 'doc-1', text: 'La rétention des topics demo est de 7 jours.',
    metadata: { source: 'runbook' }, score: 0.83 }];
  let deletedIds = null;
  await page.route('**/api/agent/knowledge**', (route) => {
    const request = route.request();
    if (request.method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(matches) });
    }
    if (request.method() === 'DELETE') {
      deletedIds = request.postDataJSON();
      return route.fulfill({ status: 204 });
    }
    return route.fallback();
  });

  await page.click('#knowledge-panel button[type=submit]');
  await page.waitForSelector('#knowledge-panel .card');
  assert.match(await page.$eval('#knowledge-panel .card', (node) => node.textContent),
    /rétention[\s\S]*source : runbook/);

  await page.click('#knowledge-panel .card button:has-text("Retirer")');
  await page.waitForSelector('dialog#confirm[open]');
  await page.click('#confirm-accept');
  await page.waitForSelector('#knowledge-panel .card', { state: 'detached' });
  assert.deepEqual(deletedIds, ['doc-1']);

  await page.unroute('**/api/agent/knowledge**');
});

await check('ajouter un document envoie le texte et les métadonnées, puis referme le panneau', async () => {
  let posted = null;
  await page.route('**/api/agent/knowledge**', (route) => {
    if (route.request().method() !== 'POST') return route.fallback();
    posted = route.request().postDataJSON();
    return route.fulfill({ status: 201, contentType: 'application/json', body: JSON.stringify(['doc-2']) });
  });

  await page.click('#knowledge-panel button:has-text("Ajouter un document")');
  await page.waitForSelector('.knowledge-add');
  await page.locator('.knowledge-add textarea').nth(0).fill('Le déploiement Flink se fait le mardi.');
  await page.locator('.knowledge-add textarea').nth(1).fill('{"source":"runbook"}');
  await page.click('.knowledge-add button:has-text("Ajouter")');
  await page.waitForSelector('.knowledge-add', { state: 'detached' });
  assert.deepEqual(posted, [{ text: 'Le déploiement Flink se fait le mardi.', metadata: { source: 'runbook' } }]);

  await page.unroute('**/api/agent/knowledge**');
});

await check('les résumés durables s’affichent et se retirent depuis leur carte', async () => {
  const summary = {
    id: 'summary-1', owner: 'kex-agent-api', kind: 'SUMMARY', title: 'Purger les topics de test',
    markdown: 'Demande : Purger les topics de test\nRésultat : trois topics purgés.',
    evidence: 'Échange terminé normalement', conversationId: 'conv-1',
    createdAt: '2026-09-22T08:00:00Z', status: 'READY', reviewedBy: null, reviewedAt: null, reviewReason: null,
  };
  let removed = false;
  await page.route('**/api/agent/memory/summaries**', (route) => {
    const request = route.request();
    if (request.method() === 'GET') {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(removed ? [] : [summary]) });
    }
    if (request.method() === 'DELETE') {
      removed = true;
      return route.fulfill({ status: 204 });
    }
    return route.fallback();
  });

  await reopen('knowledge');
  await page.waitForSelector('#summaries-list .card');
  assert.match(await page.$eval('#summaries-list', (node) => node.textContent), /Purger les topics de test/);

  await page.click('#summaries-list .card button:has-text("Oublier")');
  await page.waitForSelector('dialog#confirm[open]');
  await page.click('#confirm-accept');
  await page.waitForSelector('#summaries-list .card', { state: 'detached' });

  await page.unroute('**/api/agent/memory/summaries**');
});

await check('un tableau déjà rendu ne clignote pas au sondage de fond', async () => {
  // Défaut repéré sur la grille des serveurs MCP de la vue Intégrations, mais dans render() lui-même
  // (core.js), partagé par Processus, Décisions, Alertes, Audit et les topics Kafka : chaque
  // sondage de fond effaçait l'hôte avec le témoin « Chargement… », plus étroit que le tableau
  // qu'il remplace, avant de le reconstruire — un flash toutes les 15 secondes qui donnait
  // l'impression que le bloc n'occupait plus toute la largeur disponible. Vérifié ici sur
  // Processus plutôt que sur la vue Intégrations : ce job démarre l'agent avec
  // `spring.ai.mcp.client.enabled=false`, sans serveur MCP à lister.
  await page.goto(`${BASE}/#/processes`, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('#processes-table table.grid tbody tr');
  // Le pointeur reste où l'a laissé le geste précédent : posé sur le tableau, il suspend le sondage
  // de fond par conception (paused()). On l'écarte pour simuler une lecture passive.
  await page.mouse.move(0, 0);
  const widthBefore = await page.$eval('#processes-table', (node) => node.getBoundingClientRect().width);

  await page.evaluate(() => {
    window.__flashed = false;
    window.__observer = new MutationObserver(() => {
      if (document.querySelector('#processes-table > .state.loading')) window.__flashed = true;
    });
    window.__observer.observe(document.querySelector('#processes-table'), { childList: true });
  });

  // `online` déclenche un sondage de fond immédiat (voir plus haut) : plus fiable qu'une attente de
  // REFRESH_MS (15 s) réelles pour observer un cycle.
  const refreshed = page.waitForResponse((response) => response.url().includes('/api/agent/supervision/overview'));
  await context.setOffline(true);
  await page.evaluate(() => dispatchEvent(new Event('offline')));
  await context.setOffline(false);
  await page.evaluate(() => dispatchEvent(new Event('online')));
  await refreshed;
  await page.waitForTimeout(100);

  assert.equal(await page.evaluate(() => window.__flashed), false,
    'le témoin de chargement ne doit pas remplacer un tableau déjà rendu');
  const widthAfter = await page.$eval('#processes-table', (node) => node.getBoundingClientRect().width);
  assert.equal(widthAfter, widthBefore, 'le bloc garde toute sa largeur pendant le sondage de fond');
});

await check('le tableau compact de la vue d’ensemble signale qu’il défile', async () => {
  // Défaut : la barre de défilement en survol (macOS, la plupart des Chromium) ne laissait aucune
  // trace tant qu'on n'avait pas touché le pavé tactile — la dernière colonne semblait coupée au
  // bord du panneau plutôt que défilable. `scrollbar-width: thin` restitue l'indice là où le
  // navigateur l'honore ; l'ombre peinte avec le contenu (assertée ici par sa seule présence,
  // indépendante du rendu du chrome) tient partout ailleurs, Safari compris.
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('#overview-processes .scroll-x table.grid tbody tr');
  // Le débordement est provoqué, pas supposé : il dépendait des colonnes que la vue affiche.
  await page.$eval('#overview-processes', (node) => { node.style.width = '320px'; });
  // Le bascule hors-ligne juste avant ce cas déclenche son propre rechargement de fond en
  // reprenant la connexion : attendre le débordement plutôt que le lire une fois évite une course
  // avec ce second rendu.
  await page.waitForFunction(() => {
    const node = document.querySelector('#overview-processes .scroll-x');
    return node && node.scrollWidth > node.clientWidth;
  }, null, { timeout: 5000 });
  const scroll = await page.$eval('#overview-processes .scroll-x', (node) => ({
    scrollbarWidth: getComputedStyle(node).scrollbarWidth,
    hasEdgeShadow: getComputedStyle(node).backgroundImage.includes('gradient'),
  }));
  assert.equal(scroll.scrollbarWidth, 'thin');
  assert.ok(scroll.hasEdgeShadow, 'un halo de bord signale le contenu caché');
  await page.$eval('#overview-processes', (node) => { node.style.width = ''; });
});

await check('un outil qui attend des paramètres propose un exemple pré-rempli, jamais un objet vide',
  async () => {
    await page.route('**/api/agent/mcp/servers', (route) => route.fulfill({
      status: 200, contentType: 'application/json',
      body: JSON.stringify([{
        connection: 'kafka-explorer', serverName: 'kafka-explorer-mcp', version: '0.1.0',
        protocolVersion: '2025-11-25', initialized: true, circuitBreakerState: 'CLOSED',
        tools: [{
          name: 'kex_topics_prefill', description: 'Liste les topics.',
          inputSchema: {
            type: 'object', required: ['topic'],
            properties: { topic: { type: 'string' }, limit: { type: 'integer', default: 50 } },
          },
        }, {
          name: 'kex_ping_prefill', description: 'Sans paramètre.', inputSchema: { type: 'object', properties: {} },
        }],
      }]),
    }));
    await reopen('integrations?onglet=mcp');
    // Un nom d'outil propre à ce cas, jamais réutilisé ailleurs dans la suite : `reopen` force le
    // rechargement (voir son commentaire), mais ce repère reste ce qui prouve que la grille affichée
    // est celle qu'on vient de mocker ici et non celle du cas précédent, que le clic suivant
    // atteindrait sinon.
    await page.waitForSelector('.tool-list .name:has-text("kex_ping_prefill")');
    // Un sélecteur re-résolu à chaque clic, jamais un handle gardé d'un appel à l'autre : le sondage
    // de fond peut re-rendre la grille entre les deux et détacher un handle capturé trop tôt.
    await page.click('#servers .server ul.tool-list li:nth-child(1) button');
    const prefilled = await page.$eval('.invoke textarea', (node) => JSON.parse(node.value));
    assert.deepEqual(prefilled, { topic: 'exemple', limit: 50 }, 'l’exemple doit couvrir chaque paramètre déclaré');
    await page.click('#drawer-close');
    await page.waitForSelector('#drawer[hidden]', { state: 'attached' });
    await page.click('#servers .server ul.tool-list li:nth-child(2) button');
    const empty = await page.$eval('.invoke textarea', (node) => node.value);
    assert.equal(empty, '{}', 'un outil sans paramètre garde un objet vide, rien à y deviner');
    // Un panneau laissé ouvert suspend désormais le sondage de fond (voir le cas suivant) : le
    // refermer ici évite qu'il ne fige aussi la grille pour la prochaine vérification.
    await page.click('#drawer-close');
    await page.unroute('**/api/agent/mcp/servers');
  });

await check('un résultat affiché survit au sondage de fond, jusqu’à ce qu’on referme le panneau',
  async () => {
    // Défaut : la grille des serveurs MCP se reconstruisait entièrement à chaque sondage de fond
    // (15 s) comme à chaque clic sur Rafraîchir, panneau d'invocation ouvert ou non — un résultat
    // qu'on venait d'obtenir disparaissait sous les yeux, entre 9 et 19 s après l'appel selon le
    // moment où il tombait dans le cycle.
    let serverFetches = 0;
    await page.route('**/api/agent/mcp/servers', (route) => {
      serverFetches += 1;
      route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify([{
          connection: 'kafka-explorer', serverName: 'kafka-explorer-mcp', version: '0.1.0',
          protocolVersion: '2025-11-25', initialized: true, circuitBreakerState: 'CLOSED',
          tools: [{
            name: 'kex_ping_bgrefresh', description: 'Sans paramètre.',
            inputSchema: { type: 'object', properties: {} },
          }],
        }]),
      });
    });
    await page.route('**/api/agent/mcp/servers/*/tools/*', (route) => route.fulfill({
      status: 200, contentType: 'application/json', body: JSON.stringify({ ok: true }),
    }));

    await reopen('integrations?onglet=mcp');
    // Nom propre à ce cas — voir le commentaire du cas précédent sur `page.goto` vers un hash déjà
    // courant.
    await page.waitForSelector('.tool-list .name:has-text("kex_ping_bgrefresh")');
    await page.click('#servers .server ul.tool-list button');
    await page.click('.invoke button.primary');
    await page.waitForFunction(() => document.querySelector('.invoke .dump.result')?.textContent.includes('ok'));
    const fetchesWithPanelOpen = serverFetches;

    // Même déclencheur que le cas du témoin de chargement plus haut : `online` relance un sondage
    // de fond sans attendre les 15 s réelles de REFRESH_MS.
    await page.evaluate(() => dispatchEvent(new Event('online')));
    await page.waitForTimeout(200);
    assert.equal(serverFetches, fetchesWithPanelOpen,
      'un panneau ouvert doit suspendre le rafraîchissement de la grille, pas seulement son affichage');
    const output = await page.$eval('.invoke .dump.result', (node) => node.textContent);
    assert.match(output, /"ok": true/, 'le résultat doit rester affiché tel quel');

    const refreshed = page.waitForResponse((response) => response.url().endsWith('/api/agent/mcp/servers'));
    await page.click('#drawer-close');
    await page.evaluate(() => dispatchEvent(new Event('online')));
    await refreshed;
    assert.ok(serverFetches > fetchesWithPanelOpen, 'refermer le panneau doit laisser reprendre le sondage');

    await page.unroute('**/api/agent/mcp/servers');
    await page.unroute('**/api/agent/mcp/servers/*/tools/*');
  });

await check('les arguments qui ne respectent pas le schéma d’un outil sont refusés sans appel réseau',
  async () => {
    await page.route('**/api/agent/mcp/servers', (route) => route.fulfill({
      status: 200, contentType: 'application/json',
      body: JSON.stringify([{
        connection: 'kafka-explorer', serverName: 'kafka-explorer-mcp', version: '0.1.0',
        protocolVersion: '2025-11-25', initialized: true, circuitBreakerState: 'CLOSED',
        tools: [{
          name: 'kex_topics_reject', description: 'Liste les topics.',
          inputSchema: { type: 'object', required: ['topic'], properties: { topic: { type: 'string' } } },
        }],
      }]),
    }));
    let called = false;
    await page.route('**/api/agent/mcp/servers/*/tools/*', (route) => {
      called = true;
      route.fulfill({ status: 200, contentType: 'application/json', body: '{}' });
    });
    await reopen('integrations?onglet=mcp');
    // Nom propre à ce cas — voir le commentaire du cas « exemple pré-rempli » plus haut.
    await page.waitForSelector('.tool-list .name:has-text("kex_topics_reject")');
    await page.click('#servers .server ul.tool-list button');
    // Le champ est désormais pré-rempli d'un exemple valide : le vider pour tester le rejet lui-même.
    await page.fill('.invoke textarea', '{}');
    await page.click('.invoke button.primary');
    const output = await page.$eval('.invoke .dump.result', (node) => node.textContent);
    assert.match(output, /Arguments invalides/);
    assert.equal(called, false, 'la validation locale doit empêcher tout appel réseau');
    await page.click('#drawer-close');
    await page.unroute('**/api/agent/mcp/servers');
    await page.unroute('**/api/agent/mcp/servers/*/tools/*');
  });

await check('l’export CSV de l’audit déclenche un téléchargement', async () => {
  await page.goto(`${BASE}/#/audit`, { waitUntil: 'domcontentloaded' });
  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.click('#export-audit'),
  ]);
  assert.equal(download.suggestedFilename(), 'audit-kex-agent.csv');
});

await check('la sélection groupée approuve chaque décision cochée, sans nouvel endpoint de lot',
  async () => {
    await page.route('**/api/agent/supervision/decisions', (route) => route.fulfill({
      status: 200, contentType: 'application/json',
      body: JSON.stringify([decisionStub('d1'), decisionStub('d2')]),
    }));
    const approved = [];
    await page.route('**/api/agent/supervision/decisions/*/approve', (route) => {
      approved.push(route.request().url());
      route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ ...decisionStub('d1'), status: 'EXECUTED' }),
      });
    });
    await page.goto(`${BASE}/#/decisions`, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('#decisions-list .bulk-select');
    // Un locator se re-résout à chaque appel ; les poignées de `page.$$`, gardées d'un `await` à
    // l'autre, se détachent si la liste se redessine entre deux cases (« Element is not attached »).
    const boxes = page.locator('#decisions-list .bulk-select');
    for (let index = 0, count = await boxes.count(); index < count; index += 1) await boxes.nth(index).check();
    await page.waitForSelector('#decisions-bulk-bar:not([hidden])');
    await page.click('#decisions-bulk-approve');
    await page.waitForSelector('dialog#confirm[open]');
    const approvals = Promise.all([
      page.waitForResponse((response) => response.url().endsWith('/decisions/d1/approve')),
      page.waitForResponse((response) => response.url().endsWith('/decisions/d2/approve')),
    ]);
    await page.click('#confirm-accept');
    await approvals;
    await page.waitForSelector('#toasts .toast');
    assert.equal(approved.length, 2, `attendu 2 approbations, vu ${approved.length}`);
    await page.unroute('**/api/agent/supervision/decisions');
    await page.unroute('**/api/agent/supervision/decisions/*/approve');
  });

await check('la tendance des cycles se trace dès que deux cycles sont connus', async () => {
  await page.route('**/api/agent/supervision/cycles', (route) => route.fulfill({
    status: 200, contentType: 'application/json',
    body: JSON.stringify([cycleStub('c2', 3), cycleStub('c1', 1)]),
  }));
  await page.goto(`${BASE}/#/agent`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-agent-tab="performance"]');
  await page.waitForSelector('#performance svg.sparkline');
  await page.unroute('**/api/agent/supervision/cycles');
});

await check('un cycle en échec coupe la tendance au lieu de compter pour zéro anomalie', async () => {
  await page.route('**/api/agent/supervision/cycles', (route) => route.fulfill({
    status: 200, contentType: 'application/json',
    body: JSON.stringify([cycleStub('c5', 3), cycleStub('c4', 2), { ...cycleStub('c3', 0), failure: 'Modèle injoignable' },
      cycleStub('c2', 4), cycleStub('c1', 1)]),
  }));
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.click('[data-agent-tab="performance"]');
  const trend = page.locator('#performance svg.sparkline');
  await trend.waitFor();
  assert.equal(await trend.locator('polyline').count(), 2, 'la courbe est coupée au cycle en échec');
  const heights = await trend.locator('polyline').evaluateAll((lines) => lines.flatMap((line) =>
    line.getAttribute('points').split(' ').map((point) => Number(point.split(',')[1]))));
  assert.ok(heights.every((y) => y < 32), 'aucun point posé sur zéro');
  assert.match(await trend.getAttribute('aria-label'), /dont 1 non mesuré$/);
  assert.match(await page.locator('#performance').innerText(), /5 derniers, dont 1 en échec/);
  await page.unroute('**/api/agent/supervision/cycles');
});

await check('un relevé absent coupe la tendance d’un processus, un retard toléré reste sans couleur', async () => {
  // Contexte à part : ce cycle simulé ne doit pas devenir la référence des comparaisons de cycles.
  const { context: apart, page } = await freshPage();
  const row = (processId, name, state, delayMillis) => ({ processId, name, state, delayMillis, lastRun: new Date().toISOString(),
    durationMillis: 1200, note: null, coverage: { complete: true, stopReason: 'EXHAUSTED' } });
  await page.route('**/api/agent/supervision/overview', (route) => route.fulfill({ json: overviewStub({
    processesMonitored: 2, processesOk: 1,
    processes: [row('order-integration', 'Order Integration', 'WARNING', 90000), row('customer-import', 'Customer Import', 'OK', 30000)],
  }) }));
  await page.route('**/api/agent/supervision/processes/order-integration/history', (route) => route.fulfill({
    json: [90000, null, 60000, 30000].map((delayMillis, index) => ({ cycleId: `c${index}`, at: new Date().toISOString(),
      state: delayMillis == null ? 'UNKNOWN' : 'WARNING', delayMillis })) }));
  await page.goto(`${BASE}/#/processes`, { waitUntil: 'domcontentloaded' });
  const line = (name) => page.locator('#processes-table tbody tr', { hasText: name });
  await line('Customer Import').waitFor();
  assert.equal(await line('Order Integration').locator('td.warn').count(), 1, 'le retard d’un processus en attention est signalé');
  assert.equal(await line('Customer Import').locator('td.warn').count(), 0, 'un processus OK ne porte pas de couleur d’alerte');
  await line('Order Integration').click();
  const trend = page.locator('#drawer svg.sparkline');
  await trend.waitFor();
  assert.equal(await trend.locator('polyline').count(), 1);
  assert.equal(await trend.locator('circle').count(), 1, 'le relevé isolé après le trou reste visible');
  // Un `dl` par ligne : la marge du navigateur étirait chaque panneau de détail.
  const margins = await page.locator('#drawer dl.definition').evaluateAll((rows) =>
    rows.map((node) => getComputedStyle(node).marginTop + getComputedStyle(node).marginBottom));
  assert.ok(margins.length > 3 && margins.every((margin) => margin === '0px0px'), margins.join(' '));
  await apart.close();
});

await check('la console est compacte par défaut, sans titre répété, et le choix confortable est conservé', async () => {
  const { context: apart, page } = await freshPage();
  await page.setViewportSize({ width: 1920, height: 1000 });
  const names = ['Order Integration', 'Customer Import', 'Stock Sync'];
  await page.route('**/api/agent/supervision/overview', (route) => route.fulfill({ json: overviewStub({
    processesMonitored: 3, processesOk: 3,
    processes: names.map((name) => ({ processId: name.toLowerCase().replace(' ', '-'), name, state: 'OK', delayMillis: 1000,
      lastRun: new Date().toISOString(), durationMillis: 1200, note: null, coverage: { complete: true, stopReason: 'EXHAUSTED' } })),
  }) }));
  const rows = page.locator('#processes-table tbody tr');
  const rowHeight = async () => (await rows.nth(1).boundingBox()).height;
  await page.goto(`${BASE}/#/processes`, { waitUntil: 'domcontentloaded' });
  await rows.nth(2).waitFor();
  const compact = await rowHeight();
  assert.ok(compact >= 24 && compact <= 36, `rangée compacte de ${compact} px`);

  // Le titre reste au plan du document ; à l'écran, seule la barre du haut le porte.
  assert.equal(await page.getByRole('heading', { level: 1, name: 'Applications & services' }).count(), 1);
  const heading = await page.locator('#view-processes h1').boundingBox();
  assert.ok(heading.width <= 1 && heading.height <= 1, 'le titre de la vue ne se répète pas sous la barre');

  // Filtres, recherche et vues enregistrées tiennent sur une ligne ; la vue prend la largeur offerte.
  const middles = await page.locator('#view-processes .view-tools').evaluate((tools) =>
    [...tools.children].filter((node) => !node.matches('.sr-only')).map((node) => {
      const box = node.getBoundingClientRect();
      return box.top + box.height / 2;
    }));
  assert.equal(middles.length, 3);
  assert.ok(Math.max(...middles) - Math.min(...middles) <= 2, `outils sur plusieurs lignes : ${middles.join(' ')}`);
  assert.ok((await page.locator('#view-processes').boundingBox()).width > 1500, 'la vue reste plafonnée sur un écran large');

  await page.evaluate(() => localStorage.setItem('kex.agent.density', 'comfortable'));
  await page.reload({ waitUntil: 'domcontentloaded' });
  await rows.nth(2).waitFor();
  assert.ok(await rowHeight() > compact, 'le choix confortable est conservé au rechargement');
  await apart.close();
});

await check('la grille des cycles garde la colonne d’un cycle en échec et se tait sans historique', async () => {
  const { context: apart, page } = await freshPage();
  await page.setViewportSize({ width: 1440, height: 1000 });
  const at = (index) => new Date(Date.now() - (4 - index) * 60_000).toISOString();
  const row = (processId, name, state) => ({ processId, name, state, delayMillis: 90000, lastRun: at(3), durationMillis: 1200,
    note: null, coverage: { complete: true, stopReason: 'EXHAUSTED' } });
  await page.route('**/api/agent/supervision/overview', (route) => route.fulfill({ json: overviewStub({ anomaliesDetected: 2,
    processesMonitored: 2, processesOk: 1, processesWarning: 0, processesError: 1,
    processes: [row('order-integration', 'Order Integration', 'ERROR'), row('customer-import', 'Customer Import', 'OK')] }) }));
  const cycles = [0, 1, 2, 3].map((index) => ({ id: `c${index}`, at: at(index), durationMillis: 1000 + index, measured: index !== 1,
    anomaliesDetected: index === 1 ? null : index, failure: index === 1 ? 'fournisseur injoignable' : null }));
  const series = (processId, states) => ({ processId, points: states.flatMap((state, index) =>
    (state ? [{ cycleId: `c${index}`, at: at(index), state, delayMillis: index * 1000 }] : [])) });
  await page.route('**/api/agent/supervision/history', (route) => route.fulfill({ json: { cycles, processes: [
    series('order-integration', ['OK', null, 'WARNING', 'ERROR']), series('customer-import', ['OK', null, 'OK', 'OK'])] } }));
  await page.goto(`${BASE}/#/processes`, { waitUntil: 'domcontentloaded' });
  const line = (name) => page.locator('#processes-table tbody tr', { hasText: name });
  const strip = line('Order Integration').locator('svg.cycle-strip');
  await strip.waitFor();
  const states = (locator) => locator.locator('.cycle-cell').evaluateAll((cells) => cells.map((cell) => cell.dataset.state));
  assert.deepEqual(await states(strip), ['OK', 'NONE', 'WARNING', 'ERROR']);
  assert.deepEqual(await states(line('Customer Import').locator('svg.cycle-strip')), ['OK', 'NONE', 'OK', 'OK']);
  assert.match(await strip.getAttribute('aria-label'), /^4 derniers cycles : 1 OK, 1 attention, 1 erreur, 1 sans relevé ; erreur depuis /);
  assert.match(await strip.locator('.cycle-cell title').nth(1).textContent(), /cycle en échec, aucun relevé$/);
  // La couleur n'est jamais seule : une anomalie porte son glyphe.
  assert.deepEqual(await strip.locator('.cycle-cell:has(.cycle-glyph)').evaluateAll((cells) => cells.map((cell) => cell.dataset.state)),
    ['WARNING', 'ERROR']);
  assert.equal(await page.locator('#processes-table .cycle-legend').count(), 1);
  assert.equal(await page.locator('#processes-table th', { hasText: 'État par cycle' }).locator('button').count(), 0,
    'une colonne dessinée ne propose pas de tri');
  // Courbe du retard dans la ligne : coupée au même endroit que la grille.
  const curve = line('Order Integration').locator('svg.sparkline');
  assert.equal(await curve.locator('circle').count() + await curve.locator('polyline').count(), 2);
  assert.equal(await page.locator('#processes-table .scroll-x').evaluate((node) => node.scrollWidth <= node.clientWidth), true,
    'le tableau tient à 1440 px');

  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  const bars = page.locator('#kpis .kpi[data-kind="alerts"] svg.cycle-bars');
  await bars.waitFor();
  assert.equal(await bars.locator('.missing').count(), 1, 'un cycle en échec n’est pas un cycle sans anomalie');
  assert.match(await bars.getAttribute('aria-label'), /dont 1 non mesuré$/);
  assert.equal(await page.locator('#kpis .kpi').evaluateAll((cards) => cards.every((card) => card.scrollWidth <= card.clientWidth)), true,
    'un dessin déborde de sa carte');

  // Historique illisible : le tableau reste, sans colonne de tirets ni légende orpheline.
  await page.unroute('**/api/agent/supervision/history');
  await page.route('**/api/agent/supervision/history', (route) => route.fulfill({ status: 503, json: {} }));
  await page.goto(`${BASE}/#/processes`, { waitUntil: 'domcontentloaded' });
  await page.reload({ waitUntil: 'domcontentloaded' });
  await line('Order Integration').waitFor();
  assert.equal(await page.locator('#processes-table .cycle-strip, #processes-table .cycle-legend').count(), 0);
  assert.equal(await page.locator('#processes-table th', { hasText: 'État par cycle' }).count(), 0);
  await apart.close();
});

await check('la mise à jour de politique montre un diff avant/après, pas seulement l’état visé', async () => {
  await page.goto(`${BASE}/#/agent`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-agent-tab="general"]');
  await page.waitForSelector('#agent-form');
  const before = await page.$eval('input[name="mode"]:checked', (node) => node.value);
  const other = before === 'SUPERVISED' ? 'MANUAL' : 'SUPERVISED';
  await page.check(`input[name="mode"][value="${other}"]`);
  await page.click('#agent-form button[type=submit]');
  await page.waitForSelector('#confirm[open]');
  try {
    const body = await page.$eval('#confirm-body', (node) => node.textContent);
    assert.match(body, /→/, 'le diff doit montrer un avant → après, pas seulement le nouvel état');
    // Le diff parle la langue de l'écran, pas celle de l'énumération Java.
    const labels = { AUTOMATIC: 'Automatique', SUPERVISED: 'Supervisé', MANUAL: 'Manuel' };
    assert.ok(body.includes(`${labels[before]} → ${labels[other]}`),
      `attendu ${labels[before]} → ${labels[other]} dans le diff, vu : ${body}`);
  } finally {
    // Annulé même en échec : un dialogue resté ouvert bloquait tous les cas suivants de la suite,
    // et la politique ne doit pas rester dans un état différent pour eux.
    await page.click('#confirm button[value=cancel]');
  }
});

await check('un échange retrouvé dans l’historique se réaffiche sans rejouer l’appel au modèle',
  async () => {
    await page.route('**/api/agent/chat', (route) => route.fulfill({
      status: 200, contentType: 'application/json',
      body: JSON.stringify({
        conversationId: 'conv-histoire', content: 'Réponse simulée', tools: [],
        finishReason: 'end_turn', usage: null,
      }),
    }));
    await page.goto(`${BASE}/#/chat`, { waitUntil: 'domcontentloaded' });
    await setSwitch(page, '#stream-mode', false);
    await page.fill('#prompt', 'Question de test pour l’historique');
    await page.click('#send');
    await page.waitForFunction(() => document.querySelector('#conversation-id')?.textContent === 'conv-histoire');

    await page.click('#open-history');
    await page.waitForSelector('#drawer:not([hidden])');
    const label = await page.$eval('#drawer-body .card h3', (node) => node.textContent);
    assert.match(label, /Question de test/);

    await page.click('#drawer-body .card button.primary');
    await page.waitForSelector('#drawer[hidden]', { state: 'attached' });
    const turns = await page.$$eval('#transcript li', (nodes) => nodes.length);
    assert.equal(turns, 2, 'la reprise doit réafficher le tour utilisateur et la réponse');
    await page.unroute('**/api/agent/chat');
  });

await check('le parcours guidé utilise les suggestions Kafka et demande une confirmation', async () => {
  const posted = [];
  await page.route('**/api/agent/whoami', (route) => route.fulfill({ status: 200,
    contentType: 'application/json', body: JSON.stringify({ name: 'admin', tenant: 'admin', roles: ['ADMIN'] }) }));
  await page.route('**/api/agent/kafka/topics', (route) => route.fulfill({ status: 200,
    contentType: 'application/json', body: JSON.stringify({ topics: [
      { name: 'orders.in' }, { name: 'orders.out' }], coverage: { complete: true } }) }));
  await page.route('**/api/agent/kafka/topics/orders.in/lag', (route) => route.fulfill({ status: 200,
    contentType: 'application/json', body: JSON.stringify({ groups: [{ groupId: 'orders-worker' }],
      coverage: { complete: true } }) }));
  await page.route('**/api/agent/supervision/processes', (route) => {
    const body = route.request().postDataJSON();
    posted.push(body);
    return route.fulfill({ status: 201, contentType: 'application/json', body: JSON.stringify(body) });
  });
  try {
    await page.goto(`${BASE}/#/chat`, { waitUntil: 'domcontentloaded' });
    await page.click('#start-process-wizard');
    await page.fill('#process-wizard-answer', 'Intégration des commandes');
    await page.click('#process-wizard-next');
    assert.match(await page.locator('#process-wizard-draft').innerText(), /Intégration des commandes/);
    assert.equal(await page.locator('#process-wizard-bar').evaluate((node) => node.value), 2);
    await page.fill('#process-wizard-answer', 'Vers ERP');
    await page.click('#process-wizard-next');
    await page.waitForSelector('#process-wizard-options option[value="orders.in"]', { state: 'attached' });
    await page.fill('#process-wizard-answer', 'orders.in');
    await page.click('#process-wizard-next');
    await page.fill('#process-wizard-answer', 'orders.out');
    await page.click('#process-wizard-next');
    await page.waitForSelector('#process-wizard-options option[value="orders-worker"]', { state: 'attached' });
    await page.fill('#process-wizard-answer', 'orders-worker');
    await page.click('#process-wizard-next');
    await page.click('#process-wizard-next');
    assert.equal(await page.locator('#process-wizard-answer').evaluate((node) => node.tagName), 'SELECT');
    await page.click('#process-wizard-next');
    assert.equal(posted.length, 0, 'l’aperçu ne crée rien avant confirmation');
    assert.match(await page.$eval('#process-wizard-question pre', (node) => node.textContent),
      /topics \[orders.in, orders.out\], consumer group orders-worker/);
    await page.click('#process-wizard-next');
    await page.waitForFunction(() => document.querySelector('#process-wizard').hidden);
    assert.equal(posted.length, 1);
    assert.equal(posted[0].id, 'integration-des-commandes');
    assert.equal(posted[0].hint, 'topics [orders.in, orders.out], consumer group orders-worker');
  } finally {
    await page.unroute('**/api/agent/whoami');
    await page.unroute('**/api/agent/kafka/topics');
    await page.unroute('**/api/agent/kafka/topics/orders.in/lag');
    await page.unroute('**/api/agent/supervision/processes');
  }
});

await check('le wizard exporte une association TimesFM explicite et refuse un catalogue partiel', async () => {
  const posted = [];
  let complete = true;
  const linked = [];
  const seriesId = 'lag/orders"prod';
  await page.route('**/api/agent/whoami', (route) => route.fulfill({ status: 200,
    contentType: 'application/json', body: JSON.stringify({ roles: ['ADMIN'] }) }));
  await page.route('**/api/agent/forecasts/metrics', (route) => route.fulfill({ status: 200,
    contentType: 'application/json', body: JSON.stringify({ data: [{ seriesId,
      environment: 'production', metricId: 'consumer-lag' }], coverage: { complete } }) }));
  await page.route('**/api/agent/supervision/processes', (route) => {
    const body = route.request().postDataJSON(); posted.push(body);
    return route.fulfill({ status: 201, contentType: 'application/json', body: JSON.stringify(body) });
  });
  await page.route('**/api/agent/forecasts/processes/*/associations', (route) => {
    linked.push(route.request().postDataJSON());
    return route.fulfill({ status: 200, contentType: 'application/json', body: '{}' });
  });
  const advance = async () => {
    await page.click('#start-process-wizard');
    for (const answer of ['Commandes TimesFM', 'Vers ERP', 'orders.in', 'orders.out', 'orders-worker', '']) {
      await page.fill('#process-wizard-answer', answer);
      await page.click('#process-wizard-next');
    }
    await page.waitForSelector('#process-wizard-answer option', { state: 'attached' });
  };
  try {
    await page.goto(`${BASE}/#/chat`, { waitUntil: 'domcontentloaded' });
    await advance();
    await page.waitForFunction(() => document.querySelector('#process-wizard-answer').options.length === 2);
    await page.selectOption('#process-wizard-answer', seriesId);
    await page.click('#process-wizard-next');
    await page.fill('#process-wizard-id', 'commandes-forecast');
    const yaml = await page.locator('#process-wizard-question pre').textContent();
    assert.ok(yaml.includes(`series-id: ${JSON.stringify(seriesId)}`));
    assert.ok(yaml.includes('environment: "production"'));
    assert.ok(yaml.includes('process-ids: ["commandes-forecast"]'));
    assert.equal(posted.length, 0, 'aucun POST avant confirmation TimesFM');
    await page.click('#process-wizard-next');
    await page.waitForFunction(() => !document.querySelector('#process-wizard-config').hidden);
    assert.equal(posted.length, 1, 'un seul POST après confirmation TimesFM');
    assert.deepEqual(linked, [{ associations: [{ seriesId, environment: 'production' }] }]);
    assert.match(await page.locator('#process-wizard-config-note').textContent(), /association TimesFM enregistrés/);
    assert.deepEqual(Object.keys(posted[0]).sort(), ['description', 'hint', 'id', 'name']);
    assert.ok(posted[0].hint.includes(JSON.stringify(seriesId)));
    assert.equal(await page.locator('#process-wizard-config-yaml').textContent(), yaml, 'le YAML exporté conserve exactement le contenu de l’aperçu');
    complete = false;
    await advance();
    await page.waitForFunction(() => document.querySelector('#process-wizard-note').textContent.includes('incomplet'));
    assert.equal(await page.locator('#process-wizard-answer option').count(), 1);
    await page.click('#process-wizard-next');
    assert.ok(!(await page.locator('#process-wizard-question pre').innerText()).includes('process-links'));
    await page.click('#process-wizard-close');
    assert.equal(posted.length, 1);
  } finally {
    await page.unroute('**/api/agent/whoami');
    await page.unroute('**/api/agent/forecasts/metrics');
    await page.unroute('**/api/agent/forecasts/processes/*/associations');
    await page.unroute('**/api/agent/supervision/processes');
  }
});

await check('les changements mesurés apparaissent entre deux cycles sans historique inventé', async () => {
  let cycle = 'ui-before';
  const previousContext = await page.evaluate(() => localStorage.getItem('kex.agent.operator-context'));
  await page.evaluate(() => localStorage.setItem('kex.agent.operator-context',
    JSON.stringify({ process: '', period: 'all' })));
  await page.route('**/api/agent/supervision/overview', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify(overviewStub({
      agent: { ...overviewStub().agent, lastCycleId: cycle },
      anomaliesDetected: cycle === 'ui-before' ? 0 : 2,
      alerts: cycle === 'ui-before' ? [] : [1, 2].map((id) => ({
        id: `ui-alert-${id}`, processId: 'order-integration', processName: 'Order Integration',
        title: `Alerte ${id}`, severity: 'ERROR', lastSeenAt: new Date().toISOString(),
      })),
      processesWarning: cycle === 'ui-before' ? 1 : 0,
      processesError: cycle === 'ui-before' ? 0 : 1,
      processes: [{ ...overviewStub().processes[0], state: cycle === 'ui-before' ? 'WARNING' : 'ERROR' }],
    })),
  }));
  try {
    await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('#kpis .kpis-grid');
    assert.equal(await page.locator('#kpis .kpi-change').count(), 0,
      'aucune variation n’est affichée avant un deuxième cycle observé');
    cycle = 'ui-after';
    await page.evaluate(async () => (await import('/assets/supervision.js')).overview());
    assert.match(await page.locator('#kpis .kpi[data-kind="alerts"] .kpi-change').innerText(),
      /\+2 depuis le cycle précédent/);
    assert.match(await page.locator('#overview-processes .process-change-label').innerText(),
      /WARNING → ERROR/);
    assert.match(await page.locator('#overview-cycle-label').innerText(), /Dernier cycle/);
    await page.evaluate(async () => (await import('/assets/supervision.js')).overview());
    assert.equal(await page.locator('#overview-processes tr.just-changed').count(), 0,
      'un sondage sans changement ne relance pas l’animation');
  } finally {
    await page.unroute('**/api/agent/supervision/overview');
    await page.evaluate((saved) => {
      if (saved === null) localStorage.removeItem('kex.agent.operator-context');
      else localStorage.setItem('kex.agent.operator-context', saved);
    }, previousContext);
  }
});

await check('un premier lancement guide vers la création et une sélection vide rétablit les processus', async () => {
  let configured = false;
  const previous = await page.evaluate(() => ({
    context: localStorage.getItem('kex.agent.operator-context'),
    filters: localStorage.getItem('kex.agent.filters.processes'),
  }));
  await page.evaluate(() => {
    localStorage.setItem('kex.agent.operator-context', JSON.stringify({ process: '', period: 'all' }));
    localStorage.removeItem('kex.agent.filters.processes');
  });
  await page.route('**/api/agent/supervision/overview', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify(overviewStub(configured ? {} : {
      agent: { ...overviewStub().agent, lastCycleAt: null, lastCycleId: null },
      processes: [], processesMonitored: 0, processesWarning: 0,
    })),
  }));
  try {
    // Le cas précédent se termine sur #/overview : un `goto` vers le même hash ne déclenche aucun
    // `hashchange`, et la vue restait sur ses données d'avant le mock jusqu'au sondage suivant (15 s,
    // pour une attente de 10). Passer par une autre vue force le rendu.
    await page.goto(`${BASE}/#/processes`, { waitUntil: 'domcontentloaded' });
    await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('#overview-processes .empty-guide');
    assert.match(await page.locator('#overview-attention').innerText(), /Aucun processus sous surveillance/);
    await page.click('#overview-processes .empty-action');
    await page.waitForSelector('#process-wizard:not([hidden]) #process-wizard-answer');
    assert.match(page.url(), /#\/chat/);
    await page.click('#process-wizard-close');

    configured = true;
    await page.goto(`${BASE}/#/processes`, { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('#processes-table table.grid tbody tr');
    await page.click('.chip-toggle[data-filter="ERROR"]');
    await page.waitForSelector('#processes-table .empty-action');
    await page.click('#processes-table .empty-action');
    await page.waitForSelector('#processes-table table.grid tbody tr');
    assert.match(await page.locator('#processes-table').innerText(), /Order Integration/);
  } finally {
    await page.unroute('**/api/agent/supervision/overview');
    await page.evaluate((saved) => {
      for (const [key, value] of [
        ['kex.agent.operator-context', saved.context], ['kex.agent.filters.processes', saved.filters],
      ]) {
        if (value === null) localStorage.removeItem(key);
        else localStorage.setItem(key, value);
      }
    }, previous);
  }
});

await check('plusieurs processus en anomalie au même cycle affichent un regroupement corrélé', async () => {
  await page.route('**/api/agent/supervision/overview', (route) => route.fulfill({
    status: 200, contentType: 'application/json',
    body: JSON.stringify(overviewStub({
      incidents: [{
        cycleId: 'c1', detectedAt: new Date().toISOString(), processCount: 3,
        processNames: ['Order Integration', 'Billing', 'Shipping'], severity: 'ERROR', titles: ['Retard'],
      }],
    })),
  }));
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('#incident-banner .banner');
  const text = await page.$eval('#incident-banner .banner', (node) => node.textContent);
  assert.match(text, /Regroupement corrélé/);
  assert.doesNotMatch(text, /Incident probable/, 'une concomitance n’est pas un incident établi');
  assert.match(text, /3 processus/);
  await page.unroute('**/api/agent/supervision/overview');
});

await check('un processus se met en maintenance, et une fenêtre active propose de la lever',
  async () => {
    let maintenanceActive = false;
    await page.route('**/api/agent/supervision/overview', (route) => route.fulfill({
      status: 200, contentType: 'application/json',
      body: JSON.stringify(overviewStub({
        maintenance: maintenanceActive
          ? [{ processId: 'order-integration', processName: 'Order Integration',
            until: new Date(Date.now() + 3600000).toISOString(), reason: 'Déploiement', declaredBy: 'x' }]
          : [],
      })),
    }));
    await page.route('**/api/agent/supervision/processes/order-integration/history', (route) => route.fulfill({
      status: 200, contentType: 'application/json', body: '[]',
    }));
    await page.route('**/api/agent/supervision/processes/order-integration/maintenance', (route) => {
      if (route.request().method() !== 'POST') return route.fallback();
      maintenanceActive = true;
      return route.fulfill({
        status: 200, contentType: 'application/json',
        body: JSON.stringify({ processId: 'order-integration', processName: 'Order Integration',
          until: new Date(Date.now() + 7200000).toISOString(), reason: 'Déclarée depuis la console',
          declaredBy: 'ci-secret' }),
      });
    });

    await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
    await page.click('#overview-processes table.grid tbody tr');
    await page.waitForSelector('#drawer:not([hidden])');
    const declaration = page.waitForResponse((response) => response.url()
      .endsWith('/api/agent/supervision/processes/order-integration/maintenance')
      && response.request().method() === 'POST');
    await page.locator('#drawer-body button:has-text("Mettre en maintenance")').evaluate((button) => button.click());
    await declaration;
    await page.waitForSelector('#drawer', { state: 'hidden' });

    // Un second passage, avec la fenêtre désormais active, doit proposer de la lever.
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.click('#overview-processes table.grid tbody tr');
    await page.waitForSelector('#drawer:not([hidden])');
    const buttons = await page.$$eval('#drawer-body button', (nodes) => nodes.map((n) => n.textContent));
    assert.ok(buttons.some((text) => text.includes('Lever la maintenance')));

    await page.unroute('**/api/agent/supervision/overview');
    await page.unroute('**/api/agent/supervision/processes/order-integration/history');
    await page.unroute('**/api/agent/supervision/processes/order-integration/maintenance');
  });

/* ── Gouvernance : charte, file de revue, curation ────────────────────── */

await check('l’onglet Gouvernance bascule ses trois sections ensemble', async () => {
  await page.goto(`${BASE}/#/agent`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-agent-tab="governance"]');
  await page.waitForSelector('[data-agent-section="governance"]:not([hidden])');
  const hiddenCount = await page.$$eval('[data-agent-section="governance"]',
    (nodes) => nodes.filter((node) => node.hidden).length);
  assert.equal(hiddenCount, 0);
  assert.equal(await page.$eval('[data-agent-section="general"]', (node) => node.hidden), true);
});

await check('le menu du jeton affiche l’acteur et le locataire actifs', async () => {
  // Défaut possible : whoami() ne se déclenche qu'au changement de jeton (onCredentialChange), or
  // celui-ci vient de sessionStorage au premier chargement de la page et ne passe jamais par
  // credentials.set() — sans l'appel direct au démarrage, l'étiquette resterait vide indéfiniment.
  // L'étiquette vit dans le popover des actions secondaires (<details>), fermé par défaut : sans
  // l'ouvrir, elle reste hors écran même une fois remplie.
  await page.click('.action-menu summary');
  await page.waitForSelector('#whoami-label:not([hidden])', { timeout: 10000 });
  assert.match(await page.$eval('#whoami-label', (node) => node.textContent), /Connecté comme/);
  await page.click('.action-menu summary');
});

await check('la charte se rédige et affiche qui l’a écrite', async () => {
  await page.fill('#charter-markdown', 'Ne jamais redémarrer un consumer en heures ouvrées.');
  await page.fill('#charter-reason', 'Vérification navigateur');
  const written = page.waitForResponse((response) => response.url().endsWith('/api/agent/charter')
    && response.request().method() === 'PUT');
  await page.click('#charter-form button[type=submit]');
  await written;
  await page.waitForSelector('#charter-current .summary');
  assert.match(await page.$eval('#charter-current', (node) => node.textContent), /kex-agent-api/);
});

// Créée par appel direct, pas par un formulaire de proposition — il n'y en a pas dans la console,
// une compétence naît d'une conversation. Le point sous test ici est la revue, pas la proposition.
const proposal = await page.request.post(`${BASE}/api/agent/skills`, {
  headers: { Authorization: `Bearer ${TOKEN}` },
  data: {
    title: 'Vérifier le lag avant un redémarrage',
    // Un texte propre à chaque exécution : retirée à la fin de ce script, la même procédure serait
    // refusée au passage suivant contre un agent qui garde sa mémoire — à juste titre.
    markdown: `# Procédure\n1. Vérifier kex_consumer_lag avant tout redémarrage.\n\nExécution ${Date.now()}.`,
    evidence: 'Trois incidents évités', conversationId: null,
  },
});
assert.equal(proposal.status(), 201, 'la proposition de compétence a échoué en amont du test');
const proposed = await proposal.json();

await check('la file de revue affiche la compétence proposée, tous propriétaires confondus', async () => {
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.click('[data-agent-tab="governance"]');
  await page.waitForSelector('#skills-review-queue article.card');
  assert.match(await page.$eval('#skills-review-queue', (node) => node.textContent),
    /Vérifier le lag avant un redémarrage/);
});

// Le rejeu reste éteint en CI (aucune allowlist d'outils) : le point sous test est que la demande
// saisie part bien dans le corps, et que la carte dit la portée avant toute décision.
await check('la carte dit la portée et le rejeu envoie la demande saisie', async () => {
  assert.match(await page.$eval('#skills-review-queue article.card', (node) => node.textContent),
    /Domaine — sans déclencheur/);
  await page.click('#skills-review-queue article.card button:has-text("Rejouer")');
  await page.waitForSelector('dialog#confirm[open]');
  // Proposition manuelle : rien à suggérer, le champ reste vide plutôt qu'inventé.
  assert.equal(await page.inputValue('#confirm-reason'), '');
  await page.fill('#confirm-reason', 'Le lag de billing est-il stable ?');
  const probed = page.waitForResponse((response) =>
    response.url().endsWith(`/api/agent/skills/${proposed.id}/probe`));
  await page.click('#confirm-accept');
  const response = await probed;
  assert.equal(response.status(), 409);
  assert.deepEqual(response.request().postDataJSON(), { request: 'Le lag de billing est-il stable ?', repetitions: 3 });
  await page.waitForSelector('dialog#confirm', { state: 'hidden' });
});

// Le rejeu est éteint en CI : la file est simulée avec un rejeu déjà joint, pour tester la
// comparaison à l'aveugle elle-même — le côté caché avant le choix, révélé après.
await check('la comparaison à l’aveugle cache le côté jusqu’au choix', async () => {
  const run = (answer, skillsRead = []) => ({ tools: [], failedCalls: 0, inputTokens: null, outputTokens: null,
    finishReason: 'end_turn', answer, error: null, skillsRead });
  const probed = { ...proposed, probes: [{
    observedAt: new Date().toISOString(), actor: 'admin', request: 'Le lag de billing ?',
    references: [run('Réponse de référence')], candidates: [run('Réponse candidate', [proposed.id])],
    toolsAdded: [], toolsDropped: [], tools: [], reading: { outcome: 'CONFOUNDED', reasons: ['Une seule passe.'] },
  }] };
  await page.route('**/api/agent/skills/review-queue', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify([probed]) }));
  try {
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.click('[data-agent-tab="governance"]');
    await page.waitForSelector('#skills-review-queue .blind-pair');
    const before = await page.$eval('#skills-review-queue .blind-pair', (node) => node.textContent);
    assert.match(before, /Réponse A/);
    assert.doesNotMatch(before, /avec la compétence|sans la compétence/, 'le côté se lit avant le choix');
    await page.click('#skills-review-queue .blind-pair button[data-choice="a"]');
    const after = await page.$eval('#skills-review-queue .blind-pair', (node) => node.textContent);
    assert.match(after, /Réponse A — (avec|sans) la compétence/);
    assert.match(after, /Préférée : (avec|sans) la compétence/);
    assert.equal(await page.$eval('#skills-review-queue .blind-pair button[data-choice="b"]', (node) => node.disabled), true,
      'le choix se refait une fois le côté connu');
    assert.match(await page.$eval('#skills-review-queue .blind-tally', (node) => node.textContent), /Sur 1 comparaison/);
  }
  finally {
    await page.unroute('**/api/agent/skills/review-queue');
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.click('[data-agent-tab="governance"]');
    await page.waitForSelector('#skills-review-queue article.card');
  }
});

await check('une candidate déjà tranchée sous le même titre rappelle la décision et son motif', async () => {
  await page.route(`**/api/agent/skills/${proposed.id}/precedents`, (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify([{ ...proposed, id: 'ancienne',
      status: 'REJECTED', reviewedBy: 'admin', reviewedAt: new Date().toISOString(), reviewReason: 'Doublon de la charte' }]) }));
  try {
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.click('[data-agent-tab="governance"]');
    await page.waitForSelector('#skills-review-queue .precedents .banner');
    const text = await page.$eval('#skills-review-queue .precedents', (node) => node.textContent);
    assert.match(text, /Déjà tranchée/);
    assert.match(text, /rejetée .*par admin — Doublon de la charte/);
  }
  finally {
    await page.unroute(`**/api/agent/skills/${proposed.id}/precedents`);
  }
});

// Deux candidates d'un même propriétaire simulées : le point sous test est la sélection et le corps
// envoyé, le rejeu lui-même restant éteint en CI.
await check('le rejeu groupé envoie les compétences cochées d’un même propriétaire', async () => {
  const second = { ...proposed, id: `${proposed.id}-bis`, title: 'Lire la tendance du lag' };
  await page.route('**/api/agent/skills/review-queue', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify([proposed, second]) }));
  // La seconde candidate n'existe que dans cette réponse simulée : ses précédents aussi.
  await page.route(`**/api/agent/skills/${second.id}/precedents`, (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: '[]' }));
  let sent = null;
  await page.route('**/api/agent/skills/probe-together', (route) => {
    sent = route.request().postDataJSON();
    return route.fulfill({ status: 200, contentType: 'application/json', body: '[]' });
  });
  try {
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.click('[data-agent-tab="governance"]');
    await page.waitForSelector('#skills-review-queue .together-bar');
    const button = page.locator('#skills-review-queue .together-bar button');
    assert.equal(await button.isDisabled(), true, 'une seule compétence ne se rejoue pas « ensemble »');
    await page.check(`#skills-review-queue input[data-together="${proposed.id}"]`);
    assert.equal(await button.isDisabled(), true);
    await page.check(`#skills-review-queue input[data-together="${second.id}"]`);
    await button.click();
    await page.waitForSelector('dialog#confirm[open]');
    await page.fill('#confirm-reason', 'Le lag de billing est-il stable ?');
    await page.click('#confirm-accept');
    await page.waitForSelector('dialog#confirm', { state: 'hidden' });
    await page.waitForFunction(() => [...document.querySelectorAll('.toast')].some((node) => node.textContent.includes('Rejeu groupé')));
    assert.deepEqual(sent, { ids: [proposed.id, second.id], request: 'Le lag de billing est-il stable ?', repetitions: 3 });
  }
  finally {
    // La file simulée d'abord, ses précédents en dernier : retirés dans l'autre ordre, un rendu tombé
    // entre les deux — fréquent sous processeur ralenti — demandait au vrai agent les précédents
    // d'une compétence qui n'existe que dans la simulation, et son 409 finissait dans les erreurs.
    await page.unroute('**/api/agent/skills/probe-together');
    await page.unroute('**/api/agent/skills/review-queue');
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.click('[data-agent-tab="governance"]');
    await page.waitForSelector('#skills-review-queue article.card');
    await page.unroute(`**/api/agent/skills/${second.id}/precedents`);
  }
});

await check('approuver la fait disparaître de la file et apparaître dans la bibliothèque', async () => {
  await page.click('#skills-review-queue article.card button:has-text("Approuver")');
  await page.waitForSelector('dialog#confirm[open]');
  const decided = page.waitForResponse((response) =>
    response.url().endsWith(`/api/agent/skills/${proposed.id}/approve`));
  await page.click('#confirm-accept');
  await decided;
  await page.waitForSelector('#skills-review-queue [data-empty-state]');
  assert.match(await page.$eval('#skills-curation', (node) => node.textContent),
    /Vérifier le lag avant un redémarrage/);
  // Le texte présent dans tout échange, rapporté au budget par défaut.
  assert.match(await page.$eval('#skills-curation', (node) => node.textContent), /Toujours présent[\d\s\u202f]+\/\s*12[\s\u202f]000/);
});

// Le bouton Retirer ne rend que sur ce qui dépasse le plafond d'injection (5 par défaut) ou qui
// n'a pas été revu depuis longtemps — une compétence tout juste approuvée reste "Injectée", sans
// bouton. Cinq approbations supplémentaires repoussent la première "En sommeil" et lui en donnent
// un ; SkillsService.ranked classe la plus récemment approuvée d'abord, donc la première approuvée
// finit dernière — exactement la position que skip(limit) découvre.
for (let i = 0; i < 5; i += 1) {
  const filler = await page.request.post(`${BASE}/api/agent/skills`, {
    headers: { Authorization: `Bearer ${TOKEN}` },
    data: {
      title: `Compétence de remplissage ${i}`,
      markdown: `# Procédure ${i}\nÉtape unique.`,
      evidence: 'Remplissage pour dépasser le plafond d’injection', conversationId: null,
    },
  });
  assert.equal(filler.status(), 201, 'une proposition de remplissage a échoué en amont du test');
  const fillerEntry = await filler.json();
  const fillerApproved = await page.request.post(`${BASE}/api/agent/skills/${fillerEntry.id}/approve`, {
    headers: { Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json' },
    data: { reason: 'Remplissage de test' },
  });
  assert.equal(fillerApproved.status(), 200, 'une approbation de remplissage a échoué en amont du test');
}

// Ciblé par aria-label, pas par texte générique : plusieurs compétences peuvent devenir dormantes
// à la fois, chacune avec son propre bouton « Retirer ».
const retireButton = `#skills-curation button[aria-label="Retirer : ${proposed.title}"]`;

await check('annuler un retrait fonctionne sans motif rempli (formnovalidate)', async () => {
  // Défaut possible : un textarea required dans le même <form method="dialog"> que le bouton
  // Confirmer bloquerait aussi Annuler côté navigateur, sans formnovalidate sur ce bouton-là.
  // Un aller-retour de vue plutôt qu'un rechargement complet : route() ne recharge un écran que
  // sur un changement de vue détecté, et c'est ce détour qui fait relire la curation à jour.
  await reopen('agent');
  await page.click('[data-agent-tab="governance"]');
  await page.waitForSelector(retireButton);
  await page.click(retireButton);
  await page.waitForSelector('dialog#confirm[open]');
  await page.click('#confirm button[value=cancel]');
  // Un <dialog> sans l'attribut open devient display:none par défaut : attendre qu'il « ne
  // matche plus [open] » avec l'état visible implicite de waitForSelector ne se résout jamais,
  // puisqu'un dialogue fermé n'est justement plus visible. C'est sa disparition qu'il faut
  // attendre, pas une variante du même sélecteur.
  await page.waitForSelector('dialog#confirm', { state: 'hidden' });
  assert.match(await page.$eval('#skills-curation', (node) => node.textContent),
    /Vérifier le lag avant un redémarrage/);
});

await check('retirer avec un motif la fait disparaître de la bibliothèque', async () => {
  // Les cinq compétences de remplissage restent approuvées et injectées : la bibliothèque n'est pas
  // vide après ce retrait, seule la compétence dormante retirée en a disparu.
  await page.click(retireButton);
  await page.waitForSelector('dialog#confirm[open]');
  await page.fill('#confirm-reason', 'Vérification navigateur : nettoyage');
  const removed = page.waitForResponse((response) =>
    response.url().endsWith(`/api/agent/skills/${proposed.id}/retire`));
  const refreshed = page.waitForResponse((response) =>
    response.url().endsWith('/api/agent/skills/curation'));
  await page.click('#confirm-accept');
  await removed;
  await refreshed;
  const text = await page.$eval('#skills-curation', (node) => node.textContent);
  assert.doesNotMatch(text, /Vérifier le lag avant un redémarrage/);
});

await check('l’onglet Automatisations affiche un état désactivé sans le confondre avec une panne', async () => {
  // kex.agent.automation.enabled et le profil shared-memory ne sont pas actifs en CI : la route
  // répond réellement 404 ici, sans simulation — même piège documenté que pour la mémoire durable
  // et la base de connaissance.
  await page.goto(`${BASE}/#/agent`, { waitUntil: 'domcontentloaded' });
  await page.click('[data-agent-tab="automations"]');
  await page.waitForSelector('[data-agent-section="automations"]:not([hidden])');
  await page.waitForFunction(() =>
    document.querySelector('#automations-list').textContent.includes('désactivées'));
});

await check('l’automatisation planifiée se supprime depuis la liste', async () => {
  const row = {
    id: 'auto-1', owner: 'kex-agent-api', name: 'Purge des topics de test',
    prompt: 'Lister les topics de test et signaler ceux à purger.',
    cron: '0 0 8 * * MON-FRI', zone: 'Europe/Paris', enabled: true,
    nextRun: '2026-09-23T08:00:00Z', lastRun: null, status: 'IDLE', result: '',
    createdAt: '2026-09-22T08:00:00Z', updatedAt: '2026-09-22T08:00:00Z',
  };
  let deletedId = null;
  let removed = false;
  await page.route('**/api/agent/automations**', (route) => {
    const request = route.request();
    if (request.method() === 'GET' && request.url().endsWith('/api/agent/automations')) {
      return route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(removed ? [] : [row]) });
    }
    if (request.method() === 'DELETE') {
      deletedId = request.url().split('/').pop();
      removed = true;
      return route.fulfill({ status: 204 });
    }
    return route.fallback();
  });

  // La console lit dans whoami les fonctions montées et n'appelle pas une route éteinte : la
  // simulation doit donc aussi déclarer l'automatisation active, et un rechargement complet
  // relit cette déclaration.
  await page.route('**/api/agent/whoami', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, features: { ...body.features, automations: true } } });
  });
  await page.goto(`${BASE}/#/agent`, { waitUntil: 'domcontentloaded' });
  const listLoaded = page.waitForResponse((response) =>
    response.request().method() === 'GET' && response.url().endsWith('/api/agent/automations'));
  await page.reload({ waitUntil: 'domcontentloaded' });
  await listLoaded;
  await page.click('[data-agent-tab="automations"]');
  await page.waitForSelector('#automations-list table.grid');
  assert.match(await page.$eval('#automations-list', (node) => node.textContent), /Purge des topics de test/);

  await page.click('#automations-list button:has-text("Supprimer")');
  await page.waitForSelector('dialog#confirm[open]');
  await page.click('#confirm-accept');
  await page.waitForSelector('#automations-list tbody tr', { state: 'detached' });
  assert.equal(deletedId, 'auto-1');

  await page.unroute('**/api/agent/automations**');
  await page.unroute('**/api/agent/whoami');
});

await check('créer une automatisation envoie le cron et le prompt, puis referme le panneau', async () => {
  let posted = null;
  await page.route('**/api/agent/automations', (route) => {
    if (route.request().method() !== 'POST') return route.fallback();
    posted = route.request().postDataJSON();
    return route.fulfill({ status: 201, contentType: 'application/json', body: JSON.stringify({
      id: 'auto-2', owner: 'kex-agent-api', ...posted, nextRun: '2026-09-23T08:00:00Z', lastRun: null,
      status: 'IDLE', result: '', createdAt: '2026-09-22T08:00:00Z', updatedAt: '2026-09-22T08:00:00Z',
    }) });
  });

  await page.click('#create-automation');
  await page.waitForSelector('#automation-form-dialog[open]');
  await page.fill('#automation-name', 'Rapport hebdomadaire des topics inactifs');
  await page.fill('#automation-prompt', 'Lister les topics sans production depuis 7 jours.');
  await page.fill('#automation-cron', '0 0 8 * * MON');
  await page.fill('#automation-zone', 'Europe/Paris');
  await page.click('#submit-automation-form');
  await page.waitForSelector('#automation-form-dialog', { state: 'hidden' });
  assert.deepEqual(posted, {
    name: 'Rapport hebdomadaire des topics inactifs',
    prompt: 'Lister les topics sans production depuis 7 jours.',
    cron: '0 0 8 * * MON', zone: 'Europe/Paris', enabled: true,
  });

  await page.unroute('**/api/agent/automations');
});

await check('les canaux de notification affichent un état inactif par défaut', async () => {
  // Aucun channels.* n'est configuré en CI : contrairement aux résumés/automatisations, la route
  // ne répond jamais 404 (ChannelProperties existe toujours), donc « tout inactif » est ici un
  // vrai relevé du serveur, pas une simulation.
  await page.click('[data-agent-tab="notifications"]');
  await page.waitForSelector('[data-agent-section="notifications"]:not([hidden]) #channels-status dl');
  const text = await page.$eval('#channels-status', (node) => node.textContent);
  assert.match(text, /Slack[\s\S]*Inactif/);
  assert.match(text, /Teams[\s\S]*Inactif/);
  assert.match(text, /E-mail[\s\S]*Inactif/);
  assert.match(text, /Approbation entrante[\s\S]*Inactive/);
  assert.match(text, /URL de console[\s\S]*Absente/);
});

await check('un canal actif se distingue d’un canal inactif', async () => {
  await page.route('**/api/agent/channels/status', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify({
      slack: true, slackInteractiveButtons: true, teams: true, email: true, emailRecipients: 2,
      inboundApproval: true, consoleUrlConfigured: true,
    }),
  }));

  // Un aller-retour de vue plutôt qu'un rechargement complet : la même adresse ne redéclenche pas
  // route(), donc pas channels.status() — voir docs/PIEGES.md, section Console.
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  // Une navigation de fragment ne garantit pas que hashchange a été traité. Sans cette
  // attente, le retour immédiat à agent peut supprimer le changement de vue attendu.
  await page.locator('#view-overview').waitFor({ state: 'visible' });
  await page.goto(`${BASE}/#/agent`, { waitUntil: 'domcontentloaded' });
  await page.locator('#view-agent').waitFor({ state: 'visible' });
  await page.click('[data-agent-tab="notifications"]');
  await page.waitForFunction(() =>
    document.querySelector('#channels-status').textContent.includes('boutons intégrés'));
  const text = await page.$eval('#channels-status', (node) => node.textContent);
  assert.match(text, /Slack[\s\S]*Actif, boutons intégrés/);
  assert.match(text, /Teams[\s\S]*Actif, lien vers la console/);
  assert.match(text, /E-mail[\s\S]*Actif, 2 destinataires/);
  assert.match(text, /Approbation entrante[\s\S]*Active/);
  assert.match(text, /URL de console[\s\S]*Configurée/);

  await page.unroute('**/api/agent/channels/status');
});


await check('le tableau de bord se personnalise et conserve la visibilité des blocs', async () => {
  await page.goto(`${BASE}/#/overview`, { waitUntil: 'domcontentloaded' });
  await page.click('#dashboard-customizer > summary');
  await page.waitForSelector('#dashboard-customizer-panel');
  const briefChoice = page.locator('#dashboard-customizer-panel label', { hasText: 'Synthèse de l’agent' }).locator('input');
  await briefChoice.evaluate((input) => {
    input.checked = false;
    input.dispatchEvent(new Event('change', { bubbles: true }));
  });
  await page.waitForFunction(() => document.querySelector('.agent-brief-panel')?.classList.contains('dashboard-user-hidden'));
  const stored = await page.evaluate(() => JSON.parse(localStorage.getItem('kex.agent.dashboard-layout')));
  assert.equal(stored.find((item) => item.id === 'brief').visible, false);
  await briefChoice.evaluate((input) => {
    input.checked = true;
    input.dispatchEvent(new Event('change', { bubbles: true }));
  });
});

await check('le contexte opérateur est persistant et réinitialisable', async () => {
  await page.selectOption('#context-period', 'all');
  assert.equal(await page.evaluate(() => JSON.parse(localStorage.getItem('kex.agent.operator-context')).period), 'all');
  await page.click('#context-reset');
  assert.equal(await page.inputValue('#context-period'), '24h');
});

await check('la vue Activité réunit les événements opérationnels', async () => {
  await page.goto(`${BASE}/#/activity`, { waitUntil: 'domcontentloaded' });
  await page.waitForFunction(() => document.querySelector('#activity-timeline')?.children.length > 0);
  const text = await page.textContent('#activity-timeline');
  assert.ok(text.trim().length > 0);
});

await check('l’Activité nomme une décision en attente en français', async () => {
  const { context: apart, page } = await freshPage();
  await page.route('**/api/agent/supervision/overview', (route) => route.fulfill({
    json: overviewStub({ pending: [decisionStub('d-activite')], pendingApprovals: 1 }) }));
  await page.goto(`${BASE}/#/activity`, { waitUntil: 'domcontentloaded' });
  const event = page.locator('#activity-timeline .activity-event', { hasText: 'Redémarrer d-activite' });
  await event.waitFor();
  assert.match(await event.innerText(), /En attente/);
  assert.doesNotMatch(await event.innerText(), /PENDING/);
  await apart.close();
});

await check('le cockpit MCP synthétise les connexions et leurs métriques', async () => {
  await page.route('**/api/agent/mcp/servers', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify([{
      connection: 'ops-demo', initialized: true, serverName: 'demo', version: '1',
      protocolVersion: '2025-06-18', circuitBreakerState: 'CLOSED', tools: [{ name: 'status', description: 'Status' }],
    }]),
  }));
  await page.route('**/api/agent/mcp/metrics', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify([{
      connection: 'ops-demo', tool: 'status', callCount: 4, averageDurationMs: 12, p95DurationMs: 19,
      lastCallAt: new Date().toISOString(),
    }]),
  }));
  await page.route('**/api/agent/mcp/runtime-servers', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: '[]',
  }));
  await page.route('**/api/agent/mcp/storage', (route) => route.fulfill({
    status: 200, contentType: 'application/json', body: 'null',
  }));
  await reopen('integrations?onglet=mcp');
  await page.waitForSelector('#mcp-connection-cockpit table');
  const cockpit = await page.textContent('#mcp-connection-cockpit');
  assert.match(cockpit, /1 connexion/);
  assert.match(cockpit, /ops-demo/);
  assert.match(cockpit, /4/);
  await page.unroute('**/api/agent/mcp/servers');
  await page.unroute('**/api/agent/mcp/metrics');
  await page.unroute('**/api/agent/mcp/runtime-servers');
  await page.unroute('**/api/agent/mcp/storage');
});

await check('une réponse en Markdown reçue en jetons se rend mise en forme, espaces des jetons compris', async () => {
  // Jetons découpés comme les envoie le fournisseur : l'espace en tête de jeton est du contenu, et
  // `data:  de` en garde une après le séparateur.
  const tokens = ['Classement', ' :', '\n\n| Rang | Topic |', '\n|---|---:|', '\n| 1 | demo.app.topic |', '\n\nFin', ' du', ' **classement**', ' (', '[doc](https://example.org/d)', ').',
    '\n\n1. un\n2. deux\n   - sous-point', '\n\n> à vérifier', '\n\n```sql\nSELECT 1;\n```', '\n\n[piège](javascript:window.hacked=true)'];
  const body = 'event: conversation\ndata: conv-table\n\n'
    + tokens.map((t) => `event: token\n${t.split('\n').map((l) => `data: ${l}`).join('\n')}\n\n`).join('')
    + 'event: done\ndata: ok\n\n';
  await page.route('**/api/agent/chat/stream', (route) => route.fulfill({ status: 200,
    headers: { 'Content-Type': 'text/event-stream' }, body }));
  await page.goto(`${BASE}/#/chat`);
  await setSwitch(page, '#stream-mode', true);
  await page.locator('#prompt').fill('Classe les topics');
  await page.locator('#send').click();
  const table = page.locator('#transcript .chat-table').last();
  await table.waitFor();
  assert.deepEqual(await table.locator('th').allInnerTexts(), ['Rang', 'Topic']);
  assert.deepEqual(await table.locator('tbody td').allInnerTexts(), ['1', 'demo.app.topic']);
  assert.equal(await table.locator('tbody td').nth(1).evaluate((n) => n.style.textAlign), 'right');
  const answer = page.locator('#transcript .markdown-body').last();
  const text = await answer.innerText();
  assert.match(text, /Classement :/);
  assert.match(text, /Fin du classement \(doc\)\./, 'les espaces des jetons survivent au rendu');
  assert.doesNotMatch(text, /\|/, 'aucune barre de tableau ne doit rester en texte brut');
  assert.equal(await answer.locator('strong').innerText(), 'classement');
  assert.equal(await answer.locator('a').count(), 1, 'seul le lien http(s) est cliquable');
  assert.equal(await answer.locator('a').getAttribute('href'), 'https://example.org/d');
  assert.match(await answer.locator('a').getAttribute('rel'), /noopener/);
  assert.equal(await answer.locator('ol > li').count(), 2); assert.equal(await answer.locator('ol ul li').count(), 1, 'sous-liste');
  assert.match(await answer.locator('blockquote').innerText(), /à vérifier/);
  assert.equal(await answer.locator('.code-lang').textContent(), 'sql'); assert.equal(await answer.locator('pre.code-block').innerText(), 'SELECT 1;');
  assert.equal(await page.evaluate(() => window.hacked), undefined);
  await answer.locator('.code-copy').click();
  await answer.locator('.code-copy').filter({ hasText: /Copié|Copie impossible/ }).waitFor();
  await page.unroute('**/api/agent/chat/stream');
});

await check('un tableau large défile sans couper ses mots, et un tableau long garde son en-tête', async () => {
  // `overflow-wrap: anywhere` écrasait les colonnes au lieu de faire défiler : « 4 000 000 » se lisait
  // un chiffre par ligne sur un téléphone, et quarante lignes repoussaient la saisie hors de vue.
  const head = '| Topic | Partitions | Messages | Débit | Retard | Dernier message | Rétention | Statut |';
  const rows = Array.from({ length: 40 }, (_, i) => `| demo.app.topic.${i}-commandes | 12 | 4 000 000 | 1 250 | 32 000 | 2026-12-01T07:00:00Z | 7 jours | ACTIF |`);
  const tokens = ['Tableau :\n\n', head, '\n|---|---:|---:|---:|---:|---|---|---|\n', rows.join('\n'), '\n\nFin.'];
  const body = 'event: conversation\ndata: conv-wide\n\n'
    + tokens.map((t) => `event: token\n${t.split('\n').map((l) => `data: ${l}`).join('\n')}\n\n`).join('')
    + 'event: done\ndata: ok\n\n';
  await page.route('**/api/agent/chat/stream', (route) => route.fulfill({ status: 200,
    headers: { 'Content-Type': 'text/event-stream' }, body }));
  await page.setViewportSize({ width: 390, height: 900 });
  try {
    await page.goto(`${BASE}/#/chat`);
    await setSwitch(page, '#stream-mode', true);
    // La transcription garde les tableaux des cas précédents : attendre celui de cette réponse.
    const before = await page.locator('#transcript .chat-table-wrap').count();
    await page.locator('#prompt').fill('Tableau large');
    await page.locator('#send').click();
    await page.waitForFunction((count) => {
      const wraps = document.querySelectorAll('#transcript .chat-table-wrap');
      return wraps.length > count && wraps[wraps.length - 1].querySelectorAll('tbody tr').length === 40;
    }, before);
    const wrap = page.locator('#transcript .chat-table-wrap').last();
    const size = await wrap.evaluate((node) => ({ width: node.clientWidth, content: node.scrollWidth,
      height: node.clientHeight, total: node.scrollHeight, viewport: innerHeight,
      // Les lignes du texte, pas la hauteur de la cellule : celle-ci est celle de sa ligne de tableau.
      numberLines: (() => {
        const range = document.createRange();
        range.selectNodeContents(node.querySelectorAll('tbody tr:first-child td')[2]);
        return new Set([...range.getClientRects()].map((rect) => Math.round(rect.top))).size;
      })() }));
    assert.ok(size.content > size.width, `le tableau défile horizontalement au lieu d’écraser ses colonnes (${JSON.stringify(size)})`);
    assert.equal(size.numberLines, 1, '« 4 000 000 » tient sur une ligne');
    assert.ok(size.height < size.total && size.height <= size.viewport * 0.7 + 1, 'un tableau long est borné en hauteur');
    await wrap.evaluate((node) => { node.scrollTop = 600; });
    const offset = await wrap.evaluate((node) => Math.round(node.querySelector('thead th').getBoundingClientRect().top
      - node.getBoundingClientRect().top));
    assert.ok(Math.abs(offset) <= 1, `l’en-tête reste collé en haut (${offset} px)`);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'la page elle-même ne déborde pas');
  } finally {
    await page.setViewportSize({ width: 1280, height: 1000 });
    await page.unroute('**/api/agent/chat/stream');
  }
});

await check('une vraie réponse en flux garde les espaces entre les mots, du fournisseur à l’écran', async () => {
  // Sans simulation de /chat/stream : le fournisseur découpe comme un vrai tokenizer, et ce que l'agent
  // relaie passe par le cadrage SSE de Spring puis par le découpeur de la console. Une espace perdue
  // à l'un des trois étages colle les mots (« Bonjour,voici »).
  await page.goto(`${BASE}/#/chat`);
  await setSwitch(page, '#stream-mode', true);
  const before = await page.locator('#transcript .markdown-body').count();
  await page.locator('#prompt').fill(`Classe les topics ${SPACED_MARKER}`);
  await page.locator('#send').click();
  await page.waitForFunction((count) => {
    const answers = document.querySelectorAll('#transcript .markdown-body');
    return answers.length > count && /orders/.test(answers[answers.length - 1].innerText);
  }, before);
  const answer = page.locator('#transcript .markdown-body').last();
  const text = await answer.innerText();
  assert.match(text, /Bonjour, voici le classement :/);
  assert.match(text, /Le topic demo\.app\.topic domine, suivi de orders\./);
  assert.deepEqual(await answer.locator('.chat-table tbody td').allInnerTexts(), ['1', 'demo.app.topic']);
});

await check('les questions de relance arrivent sous la réponse, se placent dans le champ sans partir, et se débrayent', async () => {
  const stream = 'event: conversation\ndata: conv-suggest\n\nevent: token\ndata: demo.app.topic domine.\n\nevent: done\ndata: ok\n\n';
  const asked = [];
  await page.route('**/api/agent/chat/stream', (route) => route.fulfill({ status: 200,
    headers: { 'Content-Type': 'text/event-stream' }, body: stream }));
  await page.route('**/api/agent/chat/suggestions', (route) => {
    asked.push(JSON.parse(route.request().postData()));
    route.fulfill({ status: 200, contentType: 'application/json',
      body: JSON.stringify({ suggestions: ['Quel est le retard du groupe orders ?', '<img src=x onerror="window.hacked=1">', ''], reason: null }) });
  });
  await page.evaluate(() => localStorage.removeItem('kex.agent.chat.suggestions'));
  await page.goto(`${BASE}/#/chat`);
  await page.waitForFunction(() => !document.querySelector('#suggestions-switch').hidden);
  assert.equal(await page.locator('#suggestions-mode').isChecked(), true, 'actives par défaut');
  await setSwitch(page, '#stream-mode', true);
  await page.locator('#prompt').fill('Quels topics ont le plus de messages ?');
  await page.locator('#send').click();
  const chips = page.locator('#transcript .turn-suggestions .suggestion-chip');
  await chips.first().waitFor();
  assert.deepEqual(asked.at(-1), { question: 'Quels topics ont le plus de messages ?', answer: 'demo.app.topic domine.' });
  // Le texte du modèle reste du texte : ni balise interprétée, ni puce vide.
  assert.deepEqual(await chips.allInnerTexts(), ['Quel est le retard du groupe orders ?', '<img src=x onerror="window.hacked=1">']);
  assert.equal(await page.evaluate(() => window.hacked), undefined);
  // Un clic remplit le champ et ne fait rien partir.
  const before = asked.length;
  const turns = await page.locator('#transcript .turn').count();
  await chips.first().click();
  assert.equal(await page.locator('#prompt').inputValue(), 'Quel est le retard du groupe orders ?');
  await page.waitForTimeout(300);
  assert.equal(await page.locator('#transcript .turn').count(), turns, 'rien n’est envoyé au clic');
  // Débrayées : les puces disparaissent, et la réponse suivante ne demande plus rien au serveur.
  await setSwitch(page, '#suggestions-mode', false);
  assert.equal(await page.locator('#transcript .turn-suggestions').count(), 0);
  assert.equal(await page.evaluate(() => localStorage.getItem('kex.agent.chat.suggestions')), 'off');
  await page.locator('#send').click();
  await page.locator('#transcript .turn').nth(turns + 1).waitFor();
  await page.waitForTimeout(300);
  assert.equal(asked.length, before, 'aucun appel de suggestions une fois débrayées');
  // Retenu par navigateur : la page rechargée garde l'interrupteur éteint.
  await page.reload();
  await page.waitForFunction(() => !document.querySelector('#suggestions-switch').hidden);
  assert.equal(await page.locator('#suggestions-mode').isChecked(), false);
  await page.evaluate(() => localStorage.removeItem('kex.agent.chat.suggestions'));
  await page.unroute('**/api/agent/chat/suggestions');
  await page.unroute('**/api/agent/chat/stream');
});

await check('une suggestion envoyée telle quelle est signalée, une suggestion retouchée ne l’est pas', async () => {
  const stream = 'event: conversation\ndata: conv-used\n\nevent: token\ndata: Réponse.\n\nevent: done\ndata: ok\n\n';
  const used = [];
  await page.route('**/api/agent/chat/stream', (route) => route.fulfill({ status: 200,
    headers: { 'Content-Type': 'text/event-stream' }, body: stream }));
  await page.route('**/api/agent/chat/suggestions', (route) => route.fulfill({ status: 200,
    contentType: 'application/json', body: JSON.stringify({ suggestions: ['Et le groupe orders ?'], reason: null }) }));
  await page.route('**/api/agent/chat/suggestions/used', (route) => {
    used.push(route.request().method());
    route.fulfill({ status: 204 });
  });
  await page.goto(`${BASE}/#/chat`);
  await page.waitForFunction(() => !document.querySelector('#suggestions-switch').hidden);
  // Le cas précédent laisse l'interrupteur éteint, et changer d'ancre ne recharge pas la page.
  await setSwitch(page, '#suggestions-mode', true);
  await setSwitch(page, '#stream-mode', true);
  await page.locator('#prompt').fill('Quels topics ?');
  await page.locator('#send').click();
  const chip = page.locator('#transcript .suggestion-chip').last();
  await chip.waitFor();
  await chip.click();
  await page.locator('#send').click();
  await page.waitForFunction(() => document.querySelectorAll('#transcript .suggestion-chip').length > 0
    && document.querySelectorAll('#transcript .turn').length >= 4);
  assert.deepEqual(used, ['POST'], 'la suggestion envoyée telle quelle est comptée');
  // Retouchée avant l'envoi : c'est la question de la personne.
  await page.locator('#transcript .suggestion-chip').last().click();
  await page.locator('#prompt').fill('Et le groupe orders depuis hier ?');
  await page.locator('#send').click();
  await page.waitForFunction(() => document.querySelectorAll('#transcript .turn').length >= 6);
  await page.waitForTimeout(300);
  assert.deepEqual(used, ['POST'], 'une question retouchée n’est pas comptée');
  await page.unroute('**/api/agent/chat/suggestions/used');
  await page.unroute('**/api/agent/chat/suggestions');
  await page.unroute('**/api/agent/chat/stream');
});

await check('les suggestions éteintes côté serveur cachent l’interrupteur', async () => {
  await page.route('**/api/agent/whoami', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, features: { ...body.features, suggestions: false } } });
  });
  // Un vrai rechargement : la console garde whoami pour la page, un simple changement d'ancre le relirait du cache.
  await page.goto(`${BASE}/#/chat`);
  await page.reload();
  await page.locator('#composer').waitFor();
  await page.waitForTimeout(300);
  assert.equal(await page.locator('#suggestions-switch').evaluate((node) => node.hidden), true);
  await page.unroute('**/api/agent/whoami');
});

await check('des chiffres qu’aucun outil ne fonde sont signalés sous la réponse, en flux comme en bloc', async () => {
  const evidence = { status: 'UNSUPPORTED', toolCalls: 0, unsupported: ['120 000'],
    message: 'Chiffres cités sans qu’aucun outil n’ait été appelé : 120 000' };
  await page.route('**/api/agent/chat/stream', (route) => route.fulfill({ status: 200,
    headers: { 'Content-Type': 'text/event-stream' },
    body: `event: conversation\ndata: conv-evidence\n\nevent: token\ndata: Le retard est de 120 000 messages.\n\nevent: evidence\ndata: ${JSON.stringify(evidence)}\n\nevent: done\ndata: ok\n\n` }));
  await page.goto(`${BASE}/#/chat`);
  await setSwitch(page, '#stream-mode', true);
  await page.locator('#prompt').fill('Quel est le retard ?');
  await page.locator('#send').click();
  const note = page.locator('#transcript .evidence-note');
  await note.waitFor();
  assert.match(await note.innerText(), /aucun outil n’ait été appelé : 120 000/);
  assert.equal(await note.locator('.chip.failed').count(), 1, 'le constat doit se lire comme une alerte');
  await page.unroute('**/api/agent/chat/stream');

  // Le chemin bloquant porte le même constat ; une réponse fondée n'en porte aucun.
  await page.route('**/api/agent/chat', (route) => route.fulfill({ status: 200, contentType: 'application/json',
    body: JSON.stringify({ conversationId: 'conv-evidence-2', content: 'Le retard est de 120 000 messages.',
      tools: [], finishReason: 'stop', evidence }) }));
  await setSwitch(page, '#stream-mode', false);
  await page.locator('#prompt').fill('Et en bloc ?');
  await page.locator('#send').click();
  await page.waitForFunction(() => document.querySelectorAll('#transcript .evidence-note').length >= 1);
  await page.unroute('**/api/agent/chat');
  await page.route('**/api/agent/chat', (route) => route.fulfill({ status: 200, contentType: 'application/json',
    body: JSON.stringify({ conversationId: 'conv-evidence-3', content: 'Rien à signaler.', tools: [],
      finishReason: 'stop', evidence: { status: 'GROUNDED', toolCalls: 1, unsupported: [], message: '' } }) }));
  await page.locator('#prompt').fill('Autre question ?');
  await page.locator('#send').click();
  // Le tour lui-même, pas un compte global : reprendre une autre conversation réinitialise la
  // transcription, et un compte avant/après dépendait de cet ordre.
  const grounded = page.locator('#transcript .turn', { hasText: 'Rien à signaler.' });
  await grounded.waitFor();
  assert.equal(await grounded.locator('.evidence-note').count(), 0, 'une réponse fondée ne doit rien signaler');
  await page.unroute('**/api/agent/chat');
  await setSwitch(page, '#stream-mode', true);
});

await check('une panne du fournisseur en flux propose de réessayer le même message', async () => {
  let calls = 0;
  await page.route('**/api/agent/chat/stream', (route) => {
    calls += 1;
    const body = calls === 1
      ? 'event: conversation\ndata: conv-retry\n\nevent: error\ndata: Le fournisseur du modèle a refusé la clé (HTTP 401)\n\n'
      : 'event: conversation\ndata: conv-retry\n\nevent: tool-start\ndata: {"tool":"kex_consumer_lag"}\n\nevent: tool\ndata: {"tool":"kex_consumer_lag","durationMillis":24,"failed":false}\n\nevent: token\ndata: Réponse après reprise\n\nevent: done\ndata: ok\n\n';
    return route.fulfill({ status: 200, headers: { 'Content-Type': 'text/event-stream' }, body });
  });
  await page.goto(`${BASE}/#/chat`);
  await setSwitch(page, '#stream-mode', true);
  await page.locator('#prompt').fill('Quel est le lag ?');
  await page.locator('#send').click();
  const retry = page.locator('#transcript .turn-retry');
  await retry.waitFor();
  assert.match(await page.locator('#transcript').innerText(), /refusé la clé/);
  await retry.click();
  await page.getByText('Réponse après reprise').waitFor();
  const lastTurn = page.locator('#transcript .turn.agent').last();
  assert.equal(await lastTurn.locator('.chip.running').count(), 0, 'l’indicateur en cours disparaît une fois l’outil terminé');
  assert.equal(await lastTurn.locator('.tool-chips').innerText(), 'Retard des consommateurs');
  await lastTurn.locator('.turn-tech > summary').click();
  assert.match(await lastTurn.locator('.turn-tech').innerText(), /kex_consumer_lag[\s\S]*24 ms/);
  assert.equal(await lastTurn.locator('.turn-copy').count(), 1);
  assert.equal(await lastTurn.locator('.turn-export').count(), 1);
  assert.equal(calls, 2);
  assert.equal(await retry.count(), 0);
  await page.unroute('**/api/agent/chat/stream');
});

await check('l’assistant Flink SQL pré-remplit les topics, affiche les verdicts honnêtes et résiste au rafraîchissement', async () => {
  const posted = [];
  let attempt = 0;
  await page.route('**/api/agent/kafka/topics', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      topics: [
        { name: 'orders', partitions: 6, records: { measured: true, value: 42 } },
        { name: 'payments', partitions: 3, records: { measured: true, value: 12 } },
      ],
      coverage: { complete: true },
    }),
  }));
  await page.route('**/api/agent/kafka/sql/assist', (route) => {
    attempt += 1;
    posted.push(route.request().postDataJSON());
    const payloads = [
      {
        conversationId: 'sql-conv-1',
        dialect: 'FLINK_SQL',
        sql: 'SELECT COUNT(*) FROM orders;',
        explanation: 'Compte les événements du topic orders.',
        validated: true,
        validationStatus: 'VALID',
        validationOutput: 'Syntaxe Flink SQL vérifiée.',
        attempts: 1,
        uncertainties: ['Vérifier le watermark réel sur event_time'],
        nextAction: 'Relire puis exécuter manuellement dans Argos Explorer.',
        routing: { resolvedTask: 'SQL', endpoint: 'local-sql', provider: 'openai', model: 'gemma-4-e4b-it', fallbackUsed: false },
      },
      {
        conversationId: 'sql-conv-1',
        dialect: 'FLINK_SQL',
        sql: 'SELECT * FROM inconnu;',
        explanation: 'Table supposée.',
        validated: false,
        validationStatus: 'INVALID',
        validationOutput: 'Table inconnu introuvable.',
        attempts: 3,
        uncertainties: [],
        nextAction: 'Corriger le nom de table.',
      },
      {
        conversationId: 'sql-conv-1',
        dialect: 'KSQLDB',
        sql: 'SELECT * FROM orders EMIT CHANGES;',
        explanation: 'Flux ksqlDB.',
        validated: false,
        validationStatus: 'UNAVAILABLE',
        validationOutput: 'Validateur SQL absent.',
        attempts: 1,
        uncertainties: [],
        nextAction: 'Valider manuellement avant exécution.',
      },
    ];
    return route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify(payloads[attempt - 1]),
    });
  });

  try {
    await reopen('integrations');
    await page.waitForSelector('#kafka-sql-assist-panel');
    // Le bouton de pré-remplissage est dans <details> fermé au départ : ouvrir avant d'attendre sa visibilité.
    await page.locator('#kafka-sql-assist details.advanced > summary').click();
    await page.waitForSelector('#kafka-sql-prefill-topics:not([disabled])');
    await page.locator('#kafka-sql-prefill-topics').click();
    assert.match(await page.locator('#kafka-sql-catalog').inputValue(), /Topics observés : orders, payments/);

    await page.locator('#kafka-sql-question').fill('Compter les commandes');
    await page.locator('#kafka-sql-submit').click();
    await page.waitForSelector('#kafka-sql-output .card');

    assert.equal(posted[0].dialect, 'FLINK_SQL');
    assert.match(posted[0].catalogContext, /Topics observés : orders, payments/);
    const cardText = await page.locator('#kafka-sql-output .card').innerText();
    assert.match(cardText, /Validée \(lecture seule\)/);
    assert.match(cardText, /SELECT COUNT\(\*\) FROM orders;/);
    assert.match(cardText, /Vérifier le watermark réel sur event_time/);
    assert.match(cardText, /SQL · local-sql · openai\/gemma-4-e4b-it/);

    await Promise.all([
      page.waitForResponse((res) => res.url().includes('/api/agent/kafka/topics')),
      page.locator('#refresh-tools').click(),
    ]);
    assert.match(await page.locator('#kafka-sql-output .card').innerText(), /SELECT COUNT\(\*\) FROM orders;/);

    await page.locator('#kafka-sql-question').fill('Requête invalide');
    await page.locator('#kafka-sql-submit').click();
    await page.waitForSelector('#kafka-sql-output .banner.danger');
    assert.match(await page.locator('#kafka-sql-output .card').innerText(), /Invalide selon le validateur/);

    await page.locator('#kafka-sql-dialect').selectOption('KSQLDB');
    await page.locator('#kafka-sql-question').fill('Flux orders');
    await page.locator('#kafka-sql-submit').click();
    await page.waitForFunction(() =>
      document.querySelector('#kafka-sql-output .card')?.innerText.includes('Validation indisponible'));

    await page.locator('#kafka-sql-reset').click();
    assert.equal(await page.locator('#kafka-sql-question').inputValue(), '');
  } finally {
    await page.unroute('**/api/agent/kafka/topics');
    await page.unroute('**/api/agent/kafka/sql/assist');
  }
});

await check('la vue Modèle affiche le routage multi-modèles, canary et shadow Mode A', async () => {
  await page.route('**/api/agent/llm', (route) => route.fulfill({
    status: 200,
    contentType: 'application/json',
    body: JSON.stringify({
      provider: 'routing',
      label: 'Routage par tâche',
      model: 'gpt-4o',
      gateway: false,
      local: false,
      apiKeyPresent: true,
      requestTimeout: 'PT120S',
      maxHistoryMessages: 40,
      logInteractions: false,
      embeddingProvider: 'none',
      knowledgeEnabled: false,
      warnings: ['Routage par tâche actif'],
      routing: {
        localOnly: false,
        allowedPrivateHosts: ['llama-cpp'],
        routes: { CHAT: ['primary'], SQL: ['local-sql'] },
        endpoints: [
          { name: 'primary', provider: 'OPENAI', model: 'gpt-4o', toolCalling: true, structuredOutput: true, streaming: true, maxContextTokens: 128000, circuitState: 'CLOSED' },
          { name: 'local-sql', provider: 'VLLM', model: 'gemma-4-e4b-it', toolCalling: true, structuredOutput: true, streaming: true, maxContextTokens: 32768, circuitState: 'CLOSED' },
        ],
        shadow: { enabled: true, endpoint: 'local-sql', sampleRate: 0.1, tasks: ['SQL'] },
        canary: { active: true, endpoint: 'local-sql', ratio: 0.25, tenants: ['ops'], tasks: ['REASONING'] },
        recentShadowSamples: [
          { task: 'SQL', primaryEndpoint: 'primary', shadowEndpoint: 'local-sql', primaryLatencyMillis: 420, shadowLatencyMillis: 910 },
        ],
      },
    }),
  }));

  try {
    await reopen('settings');
    await page.waitForFunction(() => document.querySelector('#llm-config')?.innerText.includes('Canary actif'));
    const text = await page.locator('#llm-config').innerText();
    assert.match(text, /Canary actif/);
    assert.match(text, /local-sql · 25 % · ops · REASONING/);
    assert.match(text, /Shadow Mode A/);
    assert.match(text, /local-sql · échantillon 10 % · SQL/);
    assert.match(text, /SQL : primary \(420 ms\) vs shadow local-sql \(910 ms\)/);
  } finally {
    await page.unroute('**/api/agent/llm');
  }
});

await check('aucune erreur de script sur le parcours', () => {
  if (scriptErrors.length) console.error('Erreurs navigateur capturées :', JSON.stringify(scriptErrors, null, 2));
  assert.deepEqual(scriptErrors, [], `erreurs navigateur : ${JSON.stringify(scriptErrors)}`);
});

await browser.close();
gateway.close();

console.log(checks.join('\n'));
if (problems.length) {
  console.error(`\n${problems.length} vérification(s) en échec :\n${problems.join('\n')}`);
  process.exit(1);
}
console.log(`\n${checks.length} vérifications passées.`);
