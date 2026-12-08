// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
// Le dépôt n'a pas de package.json : l'URL data conserve le format module sous Node 18 aussi.
const source = await readFile(new URL('../../main/resources/static/assets/a2ui-model.js', import.meta.url), 'utf8');
const {
  A2UI_VERSION, BASIC_CATALOG, KEX_CATALOG, apply, catalogOf, createStore, formatDuration, isSupported,
  measuredDisplay, parsePointer, resolveDynamic, resolvePath, toneState,
} = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

// Les identifiants de catalogue sont ceux du serveur (A2ui.java) : une divergence ne dessinerait plus rien.
const javaSource = await readFile(new URL('../../main/java/com/kex/agent/ui/A2ui.java', import.meta.url), 'utf8');
assert.ok(javaSource.includes(`"${KEX_CATALOG}"`), 'catalogue Kex identique côté serveur');
assert.ok(javaSource.includes(`"${BASIC_CATALOG}"`), 'catalogue de base identique côté serveur');
assert.ok(javaSource.includes(`VERSION = "${A2UI_VERSION}"`), 'version identique côté serveur');

const create = (extra = {}) => ({
  version: '1.0',
  createSurface: {
    surfaceId: 's1', catalogId: KEX_CATALOG,
    components: [{ id: 'root', component: 'Column', '@catalogId': BASIC_CATALOG, children: ['t'] },
      { id: 't', component: 'Title', text: { '@path': '/title' } }],
    dataModel: { title: 'Retard', groups: [{ id: 'a' }, { id: 'b' }] },
    ...extra,
  },
});

// Création : modèle et composants d'un seul message.
let store = createStore();
assert.deepEqual(apply(store, create()), []);
assert.equal(store.get('s1').components.size, 2);
assert.equal(resolvePath(store.get('s1').dataModel, '/title'), 'Retard');

// Une surface ne se recrée pas (INTEGRITY_ERROR), une version inconnue ou un type inconnu est refusé.
assert.equal(apply(store, create())[0].code, 'INTEGRITY_ERROR');
assert.match(apply(store, { ...create(), version: '0.9' })[0].message, /Version A2UI non prise en charge : 0\.9/);
assert.match(apply(store, { version: '1.0', callRendererFunction: { surfaceId: 's1' } })[0].message, /non pris en charge/);
assert.match(apply(store, { version: '1.0', createSurface: { surfaceId: 'x' }, deleteSurface: { surfaceId: 'x' } })[0].message, /un et un seul/);
assert.equal(apply(store, { version: '1.0', updateDataModel: { surfaceId: 'inconnue', value: {} } })[0].code, 'INTEGRITY_ERROR');
assert.equal(apply(store, null)[0].code, 'VALIDATION_ERROR');

// Identifiants UAX #31 : `user-card` et `1st` sont refusés, le reste du message s'applique.
const bad = apply(store, { version: '1.0', updateComponents: { surfaceId: 's1', components: [
  { id: 'user-card', component: 'Text', text: 'x' }, { id: '1st', component: 'Text', text: 'x' }, { id: 'ok_1', component: 'Text', text: 'x' }] } });
assert.equal(bad.length, 2);
assert.ok(store.get('s1').components.has('ok_1'));

// Mise à jour du modèle par pointeur, suppression par null, et le prototype reste hors d'atteinte.
assert.deepEqual(apply(store, { version: '1.0', updateDataModel: { surfaceId: 's1', path: '/a~1b/c', value: 3 } }), []);
assert.equal(store.get('s1').dataModel['a/b'].c, 3);
apply(store, { version: '1.0', updateDataModel: { surfaceId: 's1', path: '/title', value: null } });
assert.equal(resolvePath(store.get('s1').dataModel, '/title'), undefined);
assert.match(apply(store, { version: '1.0', updateDataModel: { surfaceId: 's1', path: '/__proto__/polluted', value: true } })[0].message, /refusé/);
assert.equal({}.polluted, undefined);
assert.equal(apply(store, { version: '1.0', updateDataModel: { surfaceId: 's1', value: [1] } })[0].code, 'VALIDATION_ERROR');
assert.deepEqual(apply(store, { version: '1.0', deleteSurface: { surfaceId: 's1' } }), []);
assert.equal(store.has('s1'), false);

// Pointeurs et portées : absolu depuis la racine, relatif depuis la ligne d'un gabarit.
const model = { groups: [{ id: 'a', lag: { measured: true, value: 4 } }], 'x~y': 1 };
assert.deepEqual(parsePointer('/x~0y'), ['x~y']);
assert.equal(parsePointer('relatif'), null);
assert.equal(resolvePath(model, 'id', '/groups/0'), 'a');
assert.equal(resolvePath(model, '/groups/0/lag/value', '/ailleurs'), 4);
assert.equal(resolvePath(model, '/groups/5/id'), undefined);
assert.equal(resolvePath(model, '/toString'), undefined);
assert.equal(resolveDynamic({ '@path': 'id' }, model, '/groups/0'), 'a');
assert.equal(resolveDynamic('littéral', model), 'littéral');
assert.equal(resolveDynamic({ '@call': 'formatString', args: {} }, model), undefined);

// Catalogue : celui du composant, sinon celui de la surface, jamais de repli au-delà.
const surface = { catalogId: KEX_CATALOG };
assert.equal(catalogOf({ component: 'Text', '@catalogId': BASIC_CATALOG }, surface), BASIC_CATALOG);
assert.ok(isSupported({ component: 'DataTable' }, surface));
assert.ok(!isSupported({ component: 'Text' }, surface), 'Text n’est pas dans le catalogue Kex');
assert.ok(!isSupported({ component: 'Button', '@catalogId': BASIC_CATALOG }, surface), 'pas d’action en phase 1');
assert.ok(!isSupported({ component: 'Title' }, { catalogId: null }));

// Une mesure absente n'est jamais zéro, et ne se trie pas comme un zéro.
assert.deepEqual(measuredDisplay({ measured: false, reason: 'record removed by retention' }),
  { measured: false, text: 'non mesuré', reason: 'record removed by retention', sort: null });
for (const unreadable of [undefined, null, 0, {}, { measured: true }, { measured: true, value: null }, { measured: 'yes', value: 3 }]) {
  const shown = measuredDisplay(unreadable);
  assert.equal(shown.measured, false, JSON.stringify(unreadable));
  assert.equal(shown.sort, null);
  assert.notEqual(shown.text, '0');
}
assert.equal(measuredDisplay({ measured: true, value: 0 }).text, '0', 'un zéro mesuré reste un zéro');
assert.equal(measuredDisplay({ measured: true, value: 40000 }, 'number', 'messages').text, '40 000 messages');
assert.equal(measuredDisplay({ measured: true, value: 40000 }).sort, '40000');
assert.equal(measuredDisplay({ measured: true, value: 7_200_000 }, 'duration').text, '2 h');

assert.equal(formatDuration(850), '850 ms');
assert.equal(formatDuration(42_000), '42 s');
assert.equal(formatDuration(192_000), '3 min 12 s');
assert.equal(formatDuration(7_500_000), '2 h 5 min');
assert.equal(formatDuration('x'), '—');

assert.equal(toneState('danger'), 'ERROR');
assert.equal(toneState('ok'), 'OK');
assert.equal(toneState('inventé'), 'UNKNOWN');
console.log('a2ui-model : ok');
