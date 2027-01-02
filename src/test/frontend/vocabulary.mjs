// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile('src/main/resources/static/assets/vocabulary.js', 'utf8');
const { coverageSentence, formatScore, stopReasonLabel, callStatusLabel, clusterVerdict, catchUpVerdict, measured } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

// Une couverture complète ne dit rien ; une enveloppe absente ne prétend ni l'un ni l'autre.
assert.equal(coverageSentence({ complete: true, stopReason: 'EXHAUSTED' }), null);
assert.equal(coverageSentence(null), null);
assert.equal(coverageSentence({ complete: false, stopReason: 'NOT_REPORTED' }).tone, 'unknown');
// « Relevé partiel (EXHAUSTED) » se contredisait : la contradiction est nommée, jamais l'enum brut.
const contradictory = coverageSentence({ complete: false, stopReason: 'EXHAUSTED', detail: 'deux topics sans compte' });
assert.match(contradictory.text, /contradictoire/);
assert.match(contradictory.text, /deux topics sans compte/);
assert.doesNotMatch(contradictory.text, /EXHAUSTED/);
const partial = coverageSentence({ complete: false, stopReason: 'TIME_BUDGET', notReached: ['a', 'b'] });
assert.match(partial.text, /budget de temps épuisé/);
assert.match(partial.text, /Non lu : a, b/);
assert.equal(stopReasonLabel('TOPIC_LIMIT'), 'plafond de topics atteint');
assert.equal(stopReasonLabel('NEW_REASON'), 'NEW_REASON', 'une valeur inconnue reste lisible');

// Un score sous le seuil ne s'affiche jamais égal au seuil.
assert.equal(formatScore(0.8499, 0.85), '0.849');
assert.equal(formatScore(0.84999, 0.85), '0.849');
assert.equal(formatScore(0.85, 0.85), '0.85');
assert.equal(formatScore(0.9, 0.85), '0.90');
assert.equal(formatScore(0.42, 0.85), '0.42');
assert.equal(formatScore(0.42), '0.42');
assert.equal(formatScore(null, 0.85), null, 'un score absent n’est pas zéro');

assert.equal(callStatusLabel('SUCCESS'), 'Réussi');
assert.equal(callStatusLabel('REFUSED'), 'Refusé');
assert.equal(callStatusLabel(undefined), 'statut non rendu');
assert.deepEqual(clusterVerdict('DEGRADED'), ['WARNING', 'Cluster dégradé']);
assert.deepEqual(clusterVerdict(undefined), ['UNKNOWN', 'Verdict non rendu']);
assert.deepEqual(catchUpVerdict('NOT_CATCHING_UP'), ['ERROR', 'Ne rattrape pas']);

// Une mesure absente est nulle avec sa raison, jamais zéro.
assert.deepEqual(measured({ measured: false, reason: 'premier relevé' }), { value: null, reason: 'premier relevé' });
assert.deepEqual(measured({ measured: true, value: 0 }), { value: 0, reason: null });
assert.deepEqual(measured(undefined), { value: null, reason: 'aucune mesure rendue' });
console.log('✓ vocabulaire : couverture contradictoire nommée, score jamais arrondi au seuil, mesure absente jamais zéro');
const { changeKindLabel, CAPABILITIES } = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));
assert.equal(changeKindLabel('OFFSETS_MOVED_BACK'), 'offsets reculés (réinitialisation)');
assert.equal(changeKindLabel('NEW_KIND'), 'NEW_KIND');
for (const cap of ['SCALE_CONSUMERS', 'PAUSE_CONSUMER', 'RESUME_CONSUMER', 'RESTART_CONNECTOR', 'ROLLBACK_DEPLOYMENT', 'REBALANCE_CLUSTER']) {
  assert.ok(CAPABILITIES[cap], `capacité Kafka manquante dans vocabulary.js : ${cap}`);
}

// Les phrases d'Explorer : traduites en entier ou pas du tout. Les exemples sont les vues captées.
const load = async (name) => import('data:text/javascript;base64,'
  + Buffer.from(await readFile(`src/main/resources/static/assets/${name}`, 'utf8')).toString('base64'));
const { phraseInFrench, verdictInFrench } = await load('explorer-phrases.js');
const view = async (tool) => JSON.parse(await readFile(`src/test/resources/a2ui/${tool}.view.json`, 'utf8')).dataModel;
for (const tool of ['kex_catch_up_estimate', 'kex_consumer_progress', 'kex_cluster_health', 'kex_process_health', 'kex_compare_windows']) {
  const sentences = JSON.stringify(await view(tool)).match(/"explanation":"((?:[^"\\]|\\.)*)"/);
  assert.ok(sentences, `${tool} n’a plus d’explication`);
  assert.ok(phraseInFrench(JSON.parse(`"${sentences[1]}"`)), `${tool} : « ${sentences[1]} » n’est plus reconnue`);
}
assert.equal(phraseInFrench('consumption (4.27 msg/s) does not exceed production (4.27 msg/s)'),
  'La consommation (4,27 msg/s) ne dépasse pas la production (4,27 msg/s).');
assert.equal(phraseInFrench('no controller; 2 partition(s) under-replicated'), 'aucun contrôleur ; 2 partition(s) sous-répliquées');
assert.equal(phraseInFrench('no controller; something new'), null, 'jamais à moitié');
assert.equal(phraseInFrench('PaymentGatewayTimeout: no answer within 3000 ms'), null, 'un message métier n’est pas touché');
assert.equal(phraseInFrench('billing on orders is STALLED: something new'), null);
assert.equal(verdictInFrench('STALLED'), 'BLOQUÉ');
assert.equal(verdictInFrench('constructor'), 'constructor');

// Les nombres d'une réponse : ni dates, ni heures, ni versions, ni morceaux de noms.
const { figuresIn, shownFigure } = await load('answer-figures.js');
const values = (text) => figuresIn(text).map((figure) => [figure.value, figure.unit]);
assert.deepEqual(values('40\u202f000 messages, 2,5 % et 4.27 msg/s'), [[40000, ''], [2.5, '%'], [4.27, 'msg/s']]);
assert.deepEqual(values('à 14:32, v1.11.4, le 29/12, orders-435, topic_12, 2026-12-29'), []);
assert.deepEqual(values('Il en reste 435.'), [[435, '']]);
assert.deepEqual(shownFigure('435 messages'), { value: 435, unit: '' });
assert.equal(shownFigure('15 min 46 s'), null);
assert.equal(shownFigure('29/12 15:04:06,020'), null);
console.log('✓ phrases d’Explorer et chiffres de la réponse');

// Un outil Argos déclaré a sa phrase : sinon son nom technique revient sous les réponses.
const { groupedCalls, toolPhrase } = await load('tool-phrases.js');
const declared = (await readFile('src/main/resources/tools/argos-keywords.properties', 'utf8'))
  .split('\n').filter((line) => /^[a-z]/.test(line)).map((line) => line.split('=')[0].trim());
assert.ok(declared.length > 80);
assert.deepEqual(declared.filter((tool) => toolPhrase(tool) === tool), [], 'outils sans phrase dans tool-phrases.js');
assert.equal(toolPhrase('explorer__kex_list_topics'), 'Liste des topics');
assert.equal(toolPhrase('constructor'), 'constructor');
assert.deepEqual(groupedCalls([{ tool: 'inconnu' }, { tool: 'inconnu' }, { tool: 'inconnu', failed: true }]),
  [{ label: 'inconnu', failed: false, count: 2 }, { label: 'inconnu', failed: true, count: 1 }]);
console.log('✓ phrases des outils');
