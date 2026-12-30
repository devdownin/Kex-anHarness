// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Second avis, contexte et cache, reprise à une question : l'agent réel, devant un fournisseur factice
// qui garde ce qu'il reçoit. Seul ce trajet entier dit ce dont l'agent se souvient après une reprise.
//
//   PLAYWRIGHT_MODULE=… node src/test/browser/second-avis.mjs

import assert from 'node:assert/strict';
import { createServer } from 'node:http';

const { chromium } = await import(process.env.PLAYWRIGHT_MODULE || 'playwright').then((m) => m.default || m);
const BASE = process.env.KEX_AGENT_URL ?? 'http://localhost:8081';
const TOKEN = process.env.KEX_AGENT_API_KEY ?? 'ci-secret';
const OPINION = JSON.stringify({ verdict: 'RESERVES', resume: 'Aucun relevé à l’appui.', points: ['<img src=x onerror=alert(1)>'] });

const received = [];
const gateway = createServer(async (request, response) => {
  let raw = '';
  for await (const part of request) raw += part;
  if (!request.url.includes('chat/completions')) {
    response.writeHead(200, { 'Content-Type': 'application/json' });
    return response.end('{"data":[]}');
  }
  const body = JSON.parse(raw);
  received.push(body);
  const last = String(body.messages.at(-1).content);
  const usage = { prompt_tokens: 2000, completion_tokens: 10, total_tokens: 2010, prompt_tokens_details: { cached_tokens: 1500 } };
  if (!body.stream) {
    const content = last.includes('<resultats>') ? OPINION : '{"suggestions":[]}';
    response.writeHead(200, { 'Content-Type': 'application/json' });
    return response.end(JSON.stringify({ id: 'e2e', object: 'chat.completion', created: 1, model: 'e2e', usage,
      choices: [{ index: 0, message: { role: 'assistant', content }, finish_reason: 'stop' }] }));
  }
  const chunk = (choices, extra = {}) => `data: ${JSON.stringify({ id: 'e2e', object: 'chat.completion.chunk', created: 1, model: 'e2e', choices, ...extra })}\n\n`;
  response.writeHead(200, { 'Content-Type': 'text/event-stream' });
  response.write(chunk([{ index: 0, delta: { role: 'assistant', content: `Réponse à ${last.trim()}` }, finish_reason: null }]));
  response.write(chunk([{ index: 0, delta: {}, finish_reason: 'stop' }]));
  response.write(chunk([], { usage }));
  return response.end('data: [DONE]\n\n');
});
await new Promise((done) => gateway.listen(Number(process.env.KEX_GATEWAY_PORT ?? 8098), '127.0.0.1', done));

const browser = await chromium.launch();
try {
  const page = await (await browser.newContext({ viewport: { width: 1280, height: 1000 } })).newPage();
  page.setDefaultTimeout(15000);
  page.on('dialog', () => { throw new Error('le texte d’un avis ne doit pas s’exécuter'); });
  await page.addInitScript((token) => sessionStorage.setItem('kex.agent.api-key', token), TOKEN);
  await page.goto(`${BASE}/#/chat`);
  await page.locator('#stream-mode').evaluate((input) => { if (!input.checked) input.click(); });
  const ask = async (question, answers) => {
    await page.fill('#prompt', question);
    await page.press('#prompt', 'Enter');
    await page.waitForFunction((count) => document.querySelectorAll('.turn-ask-opinion, .turn-opinion').length === count, answers);
  };
  await ask('Question alpha ?', 1);
  await ask('Question beta ?', 2);
  await ask('Question gamma ?', 3);

  const first = page.locator('#transcript .turn.agent').first();
  await first.locator('.turn-tech > summary').click();
  const tech = (await first.locator('.turn-tech').innerText()).replace(/[\u202f\u00a0]/g, ' ');
  assert.match(tech, /contexte : 2 000/);
  assert.match(tech, /cache : 75 % relus/);

  await first.getByRole('button', { name: 'Second avis' }).click();
  const opinion = first.locator('.turn-opinion');
  await opinion.getByText('Second avis : Des réserves').waitFor();
  assert.match(await opinion.innerText(), /<img src=x[\s\S]*même modèle[\s\S]*aucun outil/);
  assert.equal(await first.locator('.turn-ask-opinion').count(), 0);
  const review = received.find((body) => JSON.stringify(body.messages).includes('<resultats>'));
  assert.equal(review.tools, undefined, 'le relecteur ne reçoit aucun outil');
  if (process.env.KEX_SHOT) await page.screenshot({ path: `${process.env.KEX_SHOT}-avis.png` });

  const origin = await page.evaluate(() => JSON.parse(localStorage.getItem('kex.agent.conversations'))[0].id);
  await page.locator('#transcript .turn.user').nth(1).getByRole('button', { name: 'Reprendre d’ici' }).click();
  await page.waitForFunction(() => document.querySelectorAll('#transcript .turn').length === 2);
  assert.equal(await page.inputValue('#prompt'), 'Question beta ?');
  await page.locator('.turn-opinion').getByText('Des réserves').waitFor();
  received.length = 0;
  await ask('Question delta ?', 2);
  const chat = received.find((body) => body.stream);
  const seen = JSON.stringify(chat.messages);
  assert.match(seen, /Question alpha/);
  assert.match(seen, /Question delta/);
  assert.doesNotMatch(seen, /Question beta|Question gamma/, 'l’agent ne doit plus se souvenir de la suite');
  const kept = await page.evaluate((id) => JSON.parse(localStorage.getItem(`kex.agent.conversation.${id}`)).length, origin);
  assert.equal(kept, 6, 'l’ancienne conversation reste entière');

  await page.setViewportSize({ width: 390, height: 844 });
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth), false, 'débordement à 390');
  if (process.env.KEX_SHOT) await page.screenshot({ path: `${process.env.KEX_SHOT}-reprise-390.png` });
  console.log('Second avis, contexte et reprise : OK');
} finally {
  await browser.close();
  gateway.close();
}
