// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
const { chromium } = await import(process.env.PLAYWRIGHT_MODULE ?? 'playwright');
const root = resolve('src/main/resources/static');
let mode = 'success'; let approved = true; let posts = [];
const unsafe = '<img src=x onerror="window.hacked=true">';
// Une réponse en prose telle qu'un modèle l'écrit : titre, emphase, liens (dont un piégé), listes imbriquées, tableau, citation, code.
const rich = ['## Synthèse', '', 'Le traitement est **en retard** (*voir* [le runbook](https://example.org/runbook)) sur `prod.eu-west-1.orders.fulfillment.dead-letter.retry.v2.unbreakable_topic_segment_0123456789`.', '',
  '- Commandes : `order-integration`', '  - dernier message il y a 12 min', '- Clients : à jour', '', '1. Vérifier le topic', '2. Relancer le consommateur', '',
  '| Topic | Retard |', '|---|--:|', '| orders | 120 |', '', '> Mesure non vérifiée', '', '```sql', 'SELECT 1;', '```', '',
  '[piège](javascript:window.hacked=true) ' + unsafe].join('\n');
// La vue A2UI que le serveur produit pour kex_dlq_diagnosis (gardée à jour par DeadLetterPresenterTest),
// avec le bouton « Rafraîchir » qu'A2uiSurfaceComposer ajoute au pied.
const dlqView = JSON.parse(await readFile(resolve('src/test/resources/a2ui/kex_dlq_diagnosis.view.json'), 'utf8'));
const BASIC_CATALOG = 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json';
function dlqSurface(surfaceId, share) {
  const components = dlqView.components.map(c => (c.id === 'root' ? { ...c, children: [...c.children, 'action_refresh'] } : c));
  components.push({ id: 'action_refresh', component: 'Button', '@catalogId': BASIC_CATALOG, child: 'action_refresh_label', action: { event: { name: 'refresh', context: {} } } },
    { id: 'action_refresh_label', component: 'Text', '@catalogId': BASIC_CATALOG, text: 'Rafraîchir' });
  const dataModel = { ...dlqView.dataModel, share };
  return { tool: 'kex_dlq_diagnosis', surfaceId, messages: [{ version: '1.0', createSurface: { surfaceId, catalogId: 'https://github.com/devdownin/Kex-anHarness/a2ui/catalogs/kex/v1/catalog.json', components, dataModel } }] };
}
// Les livrables d'un audit Argos Architect (gardés à jour par MyArchitecPresentersTest) et la compétence 
// qu’Argos Architect publie : leur présence ouvre l'encart d'audit.
const reportView = JSON.parse(await readFile(resolve('src/test/resources/a2ui/myarchitec/generate_audit_report.view.json'), 'utf8'));
const reportSurface = { tool: 'generate_audit_report', surfaceId: 'kex_report1', messages: [{ version: '1.0', createSurface: { surfaceId: 'kex_report1', catalogId: 'https://github.com/devdownin/Kex-anHarness/a2ui/catalogs/kex/v1/catalog.json', ...reportView } }] };
const auditSkill = { id: 'skill-audit', title: 'software-architecture-audit — Audit d’architecture logicielle (MCP myarchitec)', markdown: '# Audit', verification: {} };
let withAudit = false;
let actions = [];
const server = createServer(async (req, res) => {
  const token = req.headers.authorization;
  if (req.url === '/api/agent/whoami') {
    res.setHeader('Content-Type', 'application/json');
    if (!['Bearer alpha', 'Bearer beta'].includes(token)) { res.writeHead(401); res.end('{}'); return; }
    res.end(JSON.stringify({ name: token.slice(7), tenant: token.slice(7), roles: ['CHAT'] })); return;
  }
  if (req.url === '/api/agent/skills/available') {
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify(token === 'Bearer alpha' && approved ? [...(withAudit ? [auditSkill] : []), { id: 'skill-1', title: 'Procédure commandes', markdown: '# Lire les faits ' + unsafe, verification: { parameters: { check: { topic: 'orders' } }, preconditions: ['Accès aux commandes'], checks: ['État des commandes documenté'] } }] : [])); return;
  }
  if (req.url === '/api/agent/ui/actions') {
    let body = ''; for await (const chunk of req) body += chunk; actions.push(JSON.parse(body));
    res.setHeader('Content-Type', 'application/json');
    res.end(JSON.stringify(dlqSurface('kex_dlq2', { measured: false, reason: 'sourceTopic was not supplied' }))); return;
  }
  if (req.url === '/api/agent/chat/stream') {
    let body = ''; for await (const chunk of req) body += chunk; posts.push(JSON.parse(body));
    res.setHeader('Content-Type', 'text/event-stream');
    res.write('event: conversation\ndata: conv-1\n\n');
    if (mode === 'hold') return;
    if (mode === 'audit') {
      for (const tool of ['bootstrap_audit', 'validate_audit_results', 'generate_audit_report']) res.write(`event: tool\ndata: {"tool":"${tool}","durationMillis":9,"failed":false}\n\n`);
      res.write('event: surface\ndata: ' + JSON.stringify(reportSurface) + '\n\n');
      res.write('event: token\ndata: Audit terminé, livrables générés.\n\nevent: done\ndata: response-complete\n\n'); res.end(); return;
    }
    res.write('event: tool\ndata: {"tool":"kex_process_health","durationMillis":9,"failed":false}\n\n');
    res.write('event: sources\ndata: [{"source":"runbook","observedAt":"2026-10-04T08:00:00Z","excerpt":"preuve"}]\n\n');
    if (mode === 'a2ui') res.write('event: surface\ndata: ' + JSON.stringify(dlqSurface('kex_dlq1', { measured: true, value: 2.5 })) + '\n\n');
    const output = mode === 'markdown' ? rich : mode === 'clarification' ? JSON.stringify({ kind: 'clarification', question: 'Quelle période examiner ?', choices: [{ label: 'Aujourd’hui', value: 'Depuis ce matin' }, { label: 'Cette semaine', value: 'Depuis lundi' }] }) : mode === 'structured' ? JSON.stringify({ kind: 'result', observations: unsafe, uncertainties: 'Période non vérifiée', nextAction: 'Préciser la période' }) : 'Observation ' + unsafe;
    res.write('event: token\n' + output.split('\n').map(line => 'data: ' + line).join('\n') + '\n\n');
    if (mode === 'error') res.write('event: error\ndata: Service indisponible\n\n');
    if (['success', 'clarification', 'structured', 'markdown', 'a2ui'].includes(mode)) res.write('event: done\ndata: response-complete\n\n');
    res.end(); return;
  }
  const path = req.url.split('?')[0];
  if (path === '/') {
    res.setHeader('Content-Type', 'text/html');
    res.end(`<meta charset="utf-8"><span id="conversation-id"></span><button id="clear-conversation">Effacer</button><ul id="transcript"></ul><ul id="tool-log"></ul><p id="tool-log-empty"></p><div id="toasts"></div><script type="module">import {prefill} from '/assets/chat.js';await prefill();</script>`);
    return;
  }
  try {
    const filename = path === '/app' ? 'app/index.html' : path.slice(1);
    if (filename.includes('..')) throw new Error();
    res.setHeader('Content-Type', filename.endsWith('.js') ? 'text/javascript' : filename.endsWith('.css') ? 'text/css' : filename.endsWith('.png') ? 'image/png' : 'text/html');
    res.end(await readFile(resolve(root, filename)));
  } catch { res.writeHead(404); res.end(); }
});
await new Promise(done => server.listen(0, '127.0.0.1', done));
const browser = await chromium.launch();
try {
  for (const width of [1440, 768, 390, 320]) {
    const context = await browser.newContext({ viewport: { width, height: 900 } });
    const page = await context.newPage(); const errors = []; page.on('pageerror', e => errors.push(String(e)));
    await page.goto(`http://127.0.0.1:${server.address().port}/app#/new`);
    assert.equal(await page.locator('#send').isDisabled(), true);
    await page.locator('#account').click(); await page.locator('#access-key').fill('alpha'); await page.locator('#connect').click();
    await page.getByText('Connecté : alpha').waitFor();
    await page.getByRole('link', { name: 'Actions prêtes à l’emploi', exact: true }).click();
    await page.getByRole('button', { name: /Procédure commandes/ }).click();
    await page.locator('#action-subject').fill('commandes');
    await page.locator('#skill-parameter-0').fill('orders');
    assert.match(await page.locator('#skill-context').innerText(), /Accès aux commandes/);
    approved = false;
    await page.locator('#prepare').click(); await page.getByText('Cette compétence a changé', { exact: false }).waitFor();
    assert.equal(posts.length, 0, 'preparing must not execute a skill');
    await page.locator('#close-action').click(); approved = true;
    await page.getByRole('button', { name: /Procédure commandes/ }).click();
    await page.locator('#action-subject').fill('commandes'); await page.locator('#skill-parameter-0').fill('orders-live');
    await page.locator('#prepare').click();
    await page.locator('#action-dialog').waitFor({ state: 'hidden' });
    assert.match(await page.locator('#prompt').inputValue(), /check \/ topic : orders-live/);
    assert.equal(posts.length, 0);
    await page.getByRole('link', { name: 'Actions prêtes à l’emploi', exact: true }).click();
    await page.locator('#guided').getByRole('button', { name: /Vérifier un processus/ }).click();
    await page.locator('#action-subject').fill('commandes'); await page.locator('#prepare').click();
    await page.locator('#send').click(); await page.locator('#run-status').getByText('Réponse reçue', { exact: true }).waitFor();
    assert.match(await page.locator('#progress').innerText(), /reste à vérifier/);
    assert.equal(await page.locator('#turns img').count(), 0);
    await page.getByText('Sources consultées', { exact: true }).click(); assert.match(await page.locator('#turns').innerText(), /runbook/);
    assert.equal(await page.evaluate(() => window.hacked), undefined);
    await page.locator('#open-expert').click();
    await page.waitForFunction(() => document.querySelector('#conversation-id')?.textContent === 'conv-1');
    assert.match(await page.locator('#transcript').innerText(), /Observation/);
    assert.equal(await page.evaluate(() => localStorage.getItem('kex.agent.conversation.conv-1')), null, 'handoff must not copy private turns to the global expert history');
    await page.goto(`http://127.0.0.1:${server.address().port}/app#/requests`);
    await page.getByRole('button', { name: 'Consulter' }).click();
    await page.locator('#run-status').getByText('Réponse reçue', { exact: true }).waitFor();
    mode = 'clarification'; await page.locator('#followup').fill('Examine les commandes'); await page.locator('#followup-send').click();
    await page.locator('#run-status').getByText('Votre réponse est nécessaire', { exact: true }).waitFor();
    const count = posts.length;
    await page.getByRole('button', { name: 'Aujourd’hui', exact: true }).click();
    assert.equal(await page.locator('#followup').inputValue(), 'Depuis ce matin');
    assert.equal(posts.length, count, 'choices must not execute automatically');
    mode = 'structured'; await page.locator('#followup-send').click();
    await page.getByRole('heading', { name: 'Ce que j’ai constaté', exact: true }).waitFor();
    assert.equal(await page.locator('#turns img').count(), 0);
    assert.match(posts.at(-1).message, /Depuis ce matin/);
    mode = 'markdown'; await page.locator('#followup').fill('Mets cela en forme'); await page.locator('#followup-send').click();
    const body = page.locator('#turns .markdown-body').last(); await body.locator('table').waitFor();
    assert.equal(await body.locator('h4').innerText(), 'Synthèse');
    assert.equal(await body.locator('strong').first().innerText(), 'en retard'); assert.equal(await body.locator('em').first().innerText(), 'voir');
    const link = body.locator('a'); assert.equal(await link.count(), 1, 'seul le lien http(s) est cliquable');
    assert.equal(await link.getAttribute('href'), 'https://example.org/runbook'); assert.match(await link.getAttribute('rel'), /noopener/); assert.equal(await link.getAttribute('target'), '_blank');
    assert.equal(await body.locator('ul > li > ul > li').count(), 1, 'sous-liste'); assert.equal(await body.locator('ol > li').count(), 2);
    assert.deepEqual(await body.locator('th').allInnerTexts(), ['Topic', 'Retard']); assert.equal(await body.locator('td').nth(1).evaluate(n => n.style.textAlign), 'right');
    assert.match(await body.locator('blockquote').innerText(), /Mesure non vérifiée/);
    assert.equal(await body.locator('.code-lang').textContent(), 'sql'); assert.equal(await body.locator('pre.code-block').innerText(), 'SELECT 1;');
    assert.equal(await body.locator('img').count(), 0); assert.equal(await page.evaluate(() => window.hacked), undefined);
    assert.ok(await body.evaluate(n => n.scrollWidth <= n.clientWidth + 1), 'la réponse ne déborde pas de son conteneur');
    await body.locator('.code-copy').click(); await body.locator('.code-copy').filter({ hasText: /Copié|Copie impossible/ }).waitFor();
    mode = 'partial'; await page.locator('#followup').fill('Précise les limites'); await page.locator('#followup-send').click();
    await page.locator('#run-status').getByText('Résultat partiel', { exact: true }).waitFor();
    // Une réponse partielle n'a pas les exports d'une synthèse : elle garde au moins sa copie.
    const partialCopy = page.locator('#turns .partial-copy').last();
    await partialCopy.click(); await partialCopy.filter({ hasText: /Copiée|Copie impossible/ }).waitFor();
    mode = 'error'; await page.locator('#followup').fill('Nouvelle vérification'); await page.locator('#followup-send').click();
    await page.locator('#run-status').getByText('Traitement interrompu', { exact: true }).waitFor();
    assert.equal(await page.locator('#turns .turn-retry').count(), 1, 'une erreur propose un bouton Réessayer');
    mode = 'hold'; await page.locator('#followup').fill('Vérification lente'); await page.locator('#followup-send').click();
    await page.locator('#run-status').getByText('En cours', { exact: true }).waitFor();
    await page.locator('#account').click(); await page.locator('#access-key').fill('beta'); await page.locator('#connect').click();
    await page.getByText('Connecté : beta').waitFor();
    await page.getByRole('link', { name: 'Mes demandes', exact: true }).click();
    await page.locator('#request-list').getByText('Aucune demande', { exact: false }).waitFor();
    assert.match(await page.locator('#request-list').innerText(), /Aucune demande/);
    assert.equal(await page.locator('#turns').innerText(), '', 'account changes clear transcript and ignore old stream');
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `no horizontal overflow at ${width}px`);
    assert.deepEqual(errors, []);
    posts = []; mode = 'success'; await context.close();
  }
  for (const width of [1440, 390]) {
    const context = await browser.newContext({ viewport: { width, height: 900 } });
    const page = await context.newPage(); const errors = []; page.on('pageerror', e => errors.push(String(e)));
    page.setDefaultTimeout(10000);
    mode = 'a2ui'; actions = [];
    await page.goto(`http://127.0.0.1:${server.address().port}/app#/new`);
    await page.locator('#account').click(); await page.locator('#access-key').fill('alpha'); await page.locator('#connect').click();
    await page.getByText('Connecté : alpha').waitFor();
    await page.locator('#prompt').fill('Pourquoi orders.payment.dlq grossit ?'); await page.locator('#send').click();
    await page.locator('#run-status').getByText('Réponse reçue', { exact: true }).waitFor();
    const view = page.locator('#turns .turn-surfaces .a2ui-surface');
    await view.waitFor();
    // Le texte de la réponse reste entier au-dessus : la vue s'ajoute, elle ne remplace rien.
    assert.match(await page.locator('#turns').innerText(), /Observation/);
    assert.equal(await view.locator('[role="heading"]').innerText(), 'File de rejets');
    assert.match(await view.innerText(), /2,5 %/);
    assert.match(await view.innerText(), /ni toute la fenêtre ni une cause/);
    assert.equal(await view.locator('table').count(), 3);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `la vue ne déborde pas à ${width}px`);
    await view.locator('.a2ui-action', { hasText: 'Rafraîchir' }).click();
    await page.locator('#turns .a2ui-surface[data-surface-id="kex_dlq2"]').waitFor();
    assert.equal(await page.locator('#turns .a2ui-surface').count(), 1, 'la vue rafraîchie prend la place de l’ancienne');
    // La part devenue non mesurée le dit, avec sa raison, et ne s'affiche jamais « 0 % ».
    const share = page.locator('#turns .a2ui-surface').getByText('non mesuré').first();
    await share.waitFor();
    assert.doesNotMatch(await page.locator('#turns .a2ui-surface').innerText(), /\b0 %/);
    assert.deepEqual({ ...actions[0].action, timestamp: undefined }, { name: 'refresh', surfaceId: 'kex_dlq1',
      sourceComponentId: 'action_refresh', timestamp: undefined, context: {} });
    // Rouverte depuis l'historique de l'onglet, la demande garde la vue rafraîchie.
    await page.reload(); await page.locator('#turns .a2ui-surface[data-surface-id="kex_dlq2"]').waitFor({ timeout: 10000 }).catch(async () => {
      await page.getByRole('link', { name: 'Mes demandes', exact: true }).click();
      await page.locator('#request-list a, #request-list button').first().click();
      await page.locator('#turns .a2ui-surface[data-surface-id="kex_dlq2"]').waitFor();
    });
    assert.deepEqual(errors, []);
    mode = 'success'; await context.close();
  }
  for (const width of [1440, 390]) {
    const context = await browser.newContext({ viewport: { width, height: 900 } });
    const page = await context.newPage(); const errors = []; page.on('pageerror', e => errors.push(String(e)));
    page.setDefaultTimeout(10000);
    withAudit = false; posts = [];
    await page.goto(`http://127.0.0.1:${server.address().port}/app#/new`);
    await page.locator('#account').click(); await page.locator('#access-key').fill('alpha'); await page.locator('#connect').click();
    await page.getByText('Connecté : alpha').waitFor();
    await page.locator('#skills .action-card').first().waitFor({ state: 'attached' });
    // Sans compétence Argos Architect approuvée, pas d'encart : rien ne promet un audit que personne ne peut faire.
    assert.equal(await page.locator('#audit-panel').isHidden(), true);
    withAudit = true;
    await page.reload(); await page.locator('#audit-panel').waitFor();
    assert.deepEqual(await page.locator('#audit-starters .action-card strong').allInnerTexts(),
      ['Auditer une application', 'Cartographier l’architecture', 'Cartographier les flux Kafka', 'Cartographier plusieurs dépôts',
        'Produire les dossiers d’un projet', 'Voir où en est un audit', 'Comparer deux audits']);
    await page.locator('#audit-starters .action-card', { hasText: 'Auditer une application' }).click();
    assert.equal(await page.locator('#action-subject-label').innerText(), 'Dépôt à auditer (chemin ou URL Git)');
    await page.locator('#action-subject').fill('/target'); await page.locator('#prepare').click();
    assert.match(await page.locator('#prompt').inputValue(), /ne lance ni run_static_analysis ni run_architecture_rules[\s\S]*Élément concerné : \/target/);
    mode = 'audit'; await page.locator('#send').click();
    await page.locator('#run-status').getByText('Réponse reçue', { exact: true }).waitFor();
    // Les étapes de l'audit se cochent aux appels reçus ; l'analyse, sautée, ne l'est pas.
    assert.deepEqual(await page.locator('#audit-progress .audit-phase small').allInnerTexts(), ['faite', 'pas encore', 'faite', 'faite']);
    const view = page.locator('#turns .turn-surfaces .a2ui-surface');
    await view.waitFor();
    assert.equal(await view.locator('[role="heading"]').first().innerText(), "Livrables de l'audit");
    const portal = view.locator('a.a2ui-external', { hasText: 'Portail de l\'audit (HTML)' });
    assert.equal(await portal.getAttribute('href'), 'http://localhost:8090/reports/audit-dashboard.html');
    assert.equal(await portal.getAttribute('target'), '_blank');
    assert.equal(await portal.getAttribute('rel'), 'noopener noreferrer');
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), `l'audit ne déborde pas à ${width}px`);
    mode = 'success';
    assert.deepEqual(errors, []);
    withAudit = false; await context.close();
  }
  console.log('✓ user workspace: guided and approved actions, streaming, sources, XSS, history, handoff, failures and account isolation at 1440/768/390/320px, A2UI views and their refresh button, Argos Architect audit starters, progress and report links');
} finally { await browser.close(); await new Promise(done => server.close(done)); }
