// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { missionTitle, progressLines, spendingText } from '../../main/resources/static/assets/architect-missions.js';

const plain = (text) => text.replace(/[\u00a0\u202f]/g, ' ');
const spent = { calls: 12, tokens: 48200, calls_without_tokens: 0, cost_usd: 0.4, known_cost_usd: 0.4, calls_without_cost: 0, limit_usd: 5, limit_tokens: 1500000 };

assert.equal(plain(spendingText(spent)), '12 appels au modèle, 48 200 jetons, 0,40 $ sur 5,00 $.');
// Un coût non communiqué ne s'affiche jamais à zéro.
assert.equal(plain(spendingText({ ...spent, cost_usd: null, known_cost_usd: 0, calls_without_cost: 12 })), '12 appels au modèle, 48 200 jetons, coût inconnu, aucun tarif configuré : arrêt à 1 500 000 jetons.');
assert.match(plain(spendingText({ ...spent, cost_usd: null, known_cost_usd: 0.1, calls_without_cost: 3 })), /au moins 0,10 \$ sur 5,00 \$/);
assert.match(spendingText({ ...spent, calls_without_tokens: 12 }), /jetons inconnus/);
assert.equal(spendingText(undefined), 'Aucun appel au modèle pour l’instant.');

assert.deepEqual(progressLines({ reading: '12/39', audit: { findings_examined: '3/13', requirements_left: 35 }, set_aside: [{}, {}] }),
  ['Code expliqué : 12/39 sujets', 'Constats relus : 3/13 ; exigences à chercher : 35', 'Mis de côté : 2, avec la raison dans mission.md']);
assert.deepEqual(progressLines({ arch_diff_alerts: [{ code: 'CAT_REGRESSION', message: 'Régression CAT' }] }),
  ['Alertes ARCH-DIFF (1) : Régression CAT']);
assert.deepEqual(progressLines({}), []);
assert.equal(missionTitle({ source: 'https://github.com/acme/orders.git', status: 'RUNNING' }), 'orders · En cours');
assert.equal(missionTitle({ source: '/target/', status: 'DONE' }), 'target · Terminée');

console.log('✓ missions d’architecture : coût, avancement et titres');
