// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
// Le suivi d'une alerte : la prendre en un clic, passer le relais avec une consigne, retrouver celles
// que la liste active ne montre plus. Le serveur est simulé avec son état : un refus et un relais s'y
// lisent comme sur le vrai, dont les règles sont vérifiées par AlertFollowUpTest.
//
//   PLAYWRIGHT_MODULE=… KEX_AGENT_URL=http://localhost:8081 node src/test/browser/alert-follow-up.mjs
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
    problems.push(`  ✗ ${name}\n      ${error.message.split('\n').slice(0, 3).join(' ')}`);
  }
}

const browser = await chromium.launch();
const ago = (minutes) => new Date(Date.now() - minutes * 60_000).toISOString();
const episodeOf = (id, title, status, extra = {}) => ({ id, alertId: `facturation::${title}`, processId: 'facturation',
  processName: 'Facturation', title, severity: 'ERROR', openedAt: ago(60), lastSeenAt: ago(3), occurrences: 4, status,
  statusAt: ago(3), statusReason: null, observations: [{ label: 'Retard', value: '5 400', tool: 'kex_consumer_lag' }],
  owner: null, notes: [], ...extra });

async function open(view, { width = 1440 } = {}) {
  const context = await browser.newContext({ viewport: { width, height: 1000 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  await throttle(context, page);
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  const episodes = {
    e1: episodeOf('e1', 'Facturation en retard', 'ACTIVE'),
    e2: episodeOf('e2', 'Rejets en hausse', 'UNCONFIRMED', { owner: 'bob', statusAt: ago(3 * 24 * 60), lastSeenAt: ago(3 * 24 * 60), statusReason: 'Relevé incomplet au dernier cycle' }),
    e3: episodeOf('e3', 'File bloquée', 'RESOLVED', { statusReason: 'Processus mesuré sans revoir le symptôme' }),
  };
  const calls = [];
  const identity = await context.request.get(`${BASE}/api/agent/whoami`, { headers: { Authorization: `Bearer ${TOKEN}` } });
  const me = (await identity.json()).name;
  const alert = () => {
    const { owner, notes } = episodes.e1;
    const relay = owner ? null : notes.findLast((note) => note.kind !== 'NOTE');
    return { id: episodes.e1.alertId, processId: 'facturation', processName: 'Facturation', title: episodes.e1.title,
      severity: 'ERROR', occurrences: 4, firstSeenAt: ago(60), lastSeenAt: ago(3), analysis: 'Le groupe ne lit plus.',
      probableCause: null, confidence: 0.8, recommendation: 'Relancer le groupe', decisionIds: [], pendingDecisionId: null,
      observations: episodes.e1.observations, handling: { episodeId: 'e1', owner,
        pendingHandover: relay?.kind === 'HANDOVER' ? relay : null, lastNote: notes.at(-1) ?? null, noteCount: notes.length } };
  };
  await page.route('**/api/agent/supervision/overview', async (route) => {
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: { ...body, alerts: [alert()], incidents: [], pending: [], anomaliesDetected: 1,
      processesMonitored: 1, agent: { ...body.agent, lastCycleAt: ago(3), lastCycleId: 'c42' } } });
  });
  await page.route('**/api/agent/supervision/alerts', (route) => route.fulfill({ json: [alert()] }));
  await page.route('**/api/agent/supervision/alerts/history', (route) => route.fulfill({ json: [episodes.e2, episodes.e3] }));
  await page.route('**/api/agent/supervision/alerts/episodes/**', async (route) => {
    const [, id, verb] = /episodes\/([^/]+)(?:\/(\w+))?$/.exec(new URL(route.request().url()).pathname);
    const episode = episodes[id];
    if (!verb) return route.fulfill({ json: episode });
    const body = route.request().postDataJSON();
    calls.push({ id, verb, body });
    if (verb === 'take' && (body.expectedOwner ?? null) !== episode.owner) {
      return route.fulfill({ status: 409, contentType: 'application/problem+json',
        body: JSON.stringify({ status: 409, detail: `${episode.owner} s'occupe maintenant de cette alerte` }) });
    }
    const kind = { take: 'TAKEN', handover: 'HANDOVER', notes: 'NOTE' }[verb];
    if (verb === 'take') episode.owner = me;
    if (verb === 'handover') episode.owner = null;
    episode.notes.push({ at: new Date().toISOString(), actor: me, kind, recipient: body.recipient || null, text: body.note || null });
    return route.fulfill({ json: episode });
  });
  await page.goto(`${BASE}/#/${view}`, { waitUntil: 'domcontentloaded' });
  await page.locator('#credentials').evaluate((dialog) => { if (dialog.open) dialog.close(); });
  return { context, page, episodes, calls, me };
}

await check('« Je m’en occupe » se prend en un clic depuis l’incident et s’y lit aussitôt', async () => {
  const { context, page, calls } = await open('incidents');
  await page.getByRole('button', { name: 'Je m’en occupe : Facturation en retard' }).click();
  await page.locator('.incident-symptom .follow-up-owner', { hasText: 'Suivie par vous' }).waitFor();
  assert.equal(await page.getByRole('button', { name: /^Je m’en occupe/ }).count(), 0);
  assert.deepEqual(calls, [{ id: 'e1', verb: 'take', body: {} }]);
  // Les deux gestes d'un symptôme ne se superposent pas.
  await page.close();
  const narrow = await open('incidents', { width: 390 });
  const boxes = await Promise.all(['Examiner : Facturation en retard', 'Je m’en occupe : Facturation en retard']
    .map((name) => narrow.page.locator('.incident-symptom').getByRole('button', { name }).boundingBox()));
  const [a, b] = boxes;
  assert.ok(a.x + a.width <= b.x || a.y + a.height <= b.y || b.y + b.height <= a.y, 'boutons superposés');
  await narrow.context.close();
  await context.close();
});

await check('le relais demande une consigne, propose quelqu’un et rend l’alerte libre', async () => {
  const { context, page, calls } = await open('alerts');
  await page.getByRole('button', { name: 'Je m’en occupe : Facturation en retard' }).click();
  await page.locator('#alerts-list .follow-up-owner', { hasText: 'Suivie par vous' }).waitFor();
  await page.getByRole('button', { name: 'Examiner : Facturation en retard' }).click();
  await page.locator('#drawer').getByRole('button', { name: /^Passer le relais/ }).click();
  await page.fill('#handover-recipient', 'bob');
  await page.fill('#confirm-reason', 'Groupe relancé, vérifier à 10 h');
  await page.click('#confirm-accept');
  const journal = page.locator('#drawer .follow-up-journal li');
  await journal.nth(1).waitFor();
  assert.match(await journal.nth(1).innerText(), /relais proposé à bob[\s\S]*vérifier à 10 h/);
  assert.match(await page.locator('#drawer .follow-up-head').innerText(), /Personne ne s’en occupe/);
  assert.deepEqual(calls.at(-1), { id: 'e1', verb: 'handover', body: { recipient: 'bob', note: 'Groupe relancé, vérifier à 10 h' } });
  await page.locator('#alerts-list .follow-up-owner', { hasText: 'Relais proposé à bob par vous' }).waitFor({ state: 'attached' });
  await context.close();
});

await check('une alerte prise entre-temps par un autre le dit et se redessine', async () => {
  const { context, page, episodes } = await open('alerts');
  const take = page.getByRole('button', { name: 'Je m’en occupe : Facturation en retard' });
  await take.waitFor();
  episodes.e1.owner = 'bob';
  await take.click();
  await page.locator('#toasts .toast.error', { hasText: 'bob' }).waitFor();
  await page.locator('#alerts-list .follow-up-owner', { hasText: 'Suivie par bob' }).waitFor();
  await page.getByRole('button', { name: 'Reprendre : Facturation en retard' }).waitFor();
  await context.close();
});

await check('l’historique distingue non confirmée et résolue, et garde le suivi ouvert aux notes', async () => {
  const { context, page, calls } = await open('alerts');
  const rows = page.locator('#alerts-history li');
  await rows.nth(1).waitFor();
  // Vieille de trois jours sous un filtre de 24 h : personne ne l'a résolue, elle reste visible.
  assert.match(await rows.nth(0).innerText(), /Non confirmée[\s\S]*Relevé incomplet[\s\S]*Suivie par bob/);
  assert.match(await rows.nth(1).innerText(), /Résolue/);
  await rows.nth(1).getByRole('button').click();
  const drawer = page.locator('#drawer');
  await drawer.getByRole('button', { name: /^Ajouter une note/ }).waitFor();
  assert.equal(await drawer.getByRole('button', { name: /^Je m’en occupe/ }).count(), 0, 'une alerte close ne se prend plus');
  await drawer.getByRole('button', { name: /^Ajouter une note/ }).click();
  await page.fill('#confirm-reason', 'Cause : <b>rééquilibrage</b>');
  await page.click('#confirm-accept');
  await drawer.locator('.follow-up-journal li', { hasText: 'Cause : <b>rééquilibrage</b>' }).waitFor();
  assert.equal(calls.at(-1).verb, 'notes');
  assert.match(page.url(), /episode=e3/);
  await context.close();
});

await browser.close();
console.log(checks.join('\n'));
if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}
console.log('\nSuivi des alertes vérifié.');
