// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
// Le dépôt n'a pas de package.json : l'URL data conserve le format module sous Node 18 aussi.
const source = await readFile(new URL('../../main/resources/static/assets/a2ui-model.js', import.meta.url), 'utf8');
const {
  A2UI_VERSION, ACTIONS, NAVIGATIONS, navigationHref, externalHref, BASIC_CATALOG, KEX_CATALOG, actionMessage, apply, catalogOf, createStore, eventAction,
  formatClock, formatDuration, formatTimestamp, isSupported, measuredDisplay, parseMermaidDiff, parsePointer, replaceSurface, timeSeries, formatMagnitude, formatAxis,
  resolveDynamic, resolvePath, toneState,
} = await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

// Les identifiants de catalogue sont ceux du serveur (A2ui.java) : une divergence ne dessinerait plus rien.
const javaSource = await readFile(new URL('../../main/java/com/kex/agent/ui/A2ui.java', import.meta.url), 'utf8');
assert.ok(javaSource.includes(`"${KEX_CATALOG}"`), 'catalogue Argos Supervisor identique côté serveur');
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
assert.ok(isSupported({ component: 'MermaidDiagram' }, surface));
assert.ok(!isSupported({ component: 'Text' }, surface), 'Text n’est pas dans le catalogue Argos Supervisor');
assert.ok(!isSupported({ component: 'TextField', '@catalogId': BASIC_CATALOG }, surface), 'pas de saisie : la vue ne fait que montrer');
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
assert.equal(measuredDisplay({ measured: true, value: 1765188897000 }, 'timestamp').text, formatTimestamp(1765188897000),
  'un instant se lit en date et heure locales, pas en nombre de millisecondes');
assert.equal(measuredDisplay({ measured: false, reason: 'DLQ activity is incomplete' }, 'timestamp').text, 'non mesuré');

assert.equal(formatDuration(850), '850 ms');
assert.equal(formatDuration(42_000), '42 s');
assert.equal(formatDuration(192_000), '3 min 12 s');
assert.equal(formatDuration(7_500_000), '2 h 5 min');
assert.equal(formatDuration('x'), '—');

assert.equal(toneState('danger'), 'ERROR');
assert.equal(toneState('ok'), 'OK');
assert.equal(toneState('inventé'), 'UNKNOWN');
console.log('a2ui-model : ok');

// ── Phase 2 : boutons, chronologie, fraîcheur ──

// Un bouton n'envoie qu'un événement de la liste blanche, jamais une fonction.
assert.deepEqual([...ACTIONS], ['refresh', 'resume']);
assert.equal(eventAction({ action: { event: { name: 'refresh', context: {} } } }), 'refresh');
assert.equal(eventAction({ action: { event: { name: 'resume' } } }), 'resume');
assert.equal(eventAction({ action: { event: { name: 'delete_topic' } } }), null, 'hors liste blanche');
assert.equal(eventAction({ action: { functionCall: { '@call': 'openUrl', args: { url: 'https://x' } } } }), null);
assert.equal(eventAction({ action: { event: { name: 'refresh' }, functionCall: {} } }), null, 'les deux formes à la fois');
assert.equal(eventAction({}), null);
assert.equal(eventAction(null), null);

// Navigation gouvernée d'ontologie : seuls les identifiants AMB-NNN produisent une adresse.
assert.ok(NAVIGATIONS.includes('open_ontology_review'));
assert.equal(navigationHref('open_ontology_review', { pairId: 'AMB-001' }), '/app/#/approvals?ontologyPair=AMB-001');
assert.equal(navigationHref('open_ontology_review', { pairId: 'javascript:alert(1)' }), null);

// Analyse Mermaid ARCH-DIFF : nœuds typés, arêtes orientées et placement topologique LR.
const diagram = parseMermaidDiff(`flowchart LR
  A["Service Facturation"]:::added
  B["Legacy API"]:::removed
  C["Parcours"]:::changed
  A -->|publie| C
  B -.-> C`);
assert.equal(diagram.nodes.length, 3);
assert.equal(diagram.edges.length, 2);
assert.equal(diagram.edges[0].label, 'publie');
assert.equal(diagram.nodes.find((n) => n.id === 'C').col, 1);

// Une navigation ouvre une adresse de la console, sans requête : décision ou revue d'ontologie AMB-NNN.
assert.deepEqual([...NAVIGATIONS], ['open_decision', 'open_ontology_review']);
assert.equal(eventAction({ action: { event: { name: 'open_decision', context: {} } } }), 'open_decision');
assert.equal(navigationHref('open_decision', { decisionId: 'dec-7f3a' }), '/#/decisions?decision=dec-7f3a');
assert.equal(navigationHref('open_decision', { decisionId: '../admin' }), null, 'pas de chemin');
assert.equal(navigationHref('open_decision', { decisionId: 'a&b=c' }), null, 'pas de paramètre ajouté');
assert.equal(navigationHref('open_decision', { decisionId: 42 }), null);
assert.equal(navigationHref('open_decision', {}), null);
assert.equal(navigationHref('refresh', { decisionId: 'dec-1' }), null, 'une action serveur n’est pas un lien');

// Une cellule « link » n'ouvre que http et https : le reste reste du texte.
assert.equal(externalHref('http://localhost:8090/reports/audit-dashboard.html'), 'http://localhost:8090/reports/audit-dashboard.html');
assert.equal(externalHref('https://audit.example/reports/a%20b.docx'), 'https://audit.example/reports/a%20b.docx');
assert.equal(externalHref('javascript:alert(1)'), null);
assert.equal(externalHref('JaVaScRiPt:alert(1)'), null);
assert.equal(externalHref('data:text/html,<script>alert(1)</script>'), null);
assert.equal(externalHref('/reports/relatif.html'), null, 'seul le relais d’Argos Supervisor est admis en relatif');
assert.equal(externalHref('/api/agent/ui/audit-reports/1.YQ.c2ln/a/audit-dashboard.html'),
  '/api/agent/ui/audit-reports/1.YQ.c2ln/a/audit-dashboard.html', 'le relais d’Argos Supervisor');
assert.equal(externalHref('//evil.example/api/agent/ui/audit-reports/x'), null);
assert.equal(externalHref('/api/agent/ui/audit-reports/x/\\evil.example'), null);
assert.equal(externalHref('/api/agent/ui/audit-reports/x/\ta'), null, 'caractère de contrôle');
assert.equal(externalHref(null), null);
assert.equal(externalHref('http://' + 'a'.repeat(2050)), null, 'trop longue');

// Le message `action` est celui de la spécification, avec un contexte vide.
const sent = actionMessage('kex_s1', 'refresh', 'action_refresh', new Date('2026-12-08T10:00:00Z'));
assert.deepEqual(sent, { version: '1.0', action: { name: 'refresh', surfaceId: 'kex_s1', sourceComponentId: 'action_refresh',
  timestamp: '2026-12-08T10:00:00.000Z', context: {} } });

// Une vue rafraîchie remplace l'ancienne dans la transcription ; absente, rien n'est réécrit.
const turns = [{ role: 'user', text: 'q' }, { role: 'agent', surfaces: [{ surfaceId: 'a' }, { surfaceId: 'b' }] }];
const replaced = replaceSurface(turns, 'b', { surfaceId: 'c' });
assert.deepEqual(replaced[1].surfaces.map((s) => s.surfaceId), ['a', 'c']);
assert.deepEqual(turns[1].surfaces.map((s) => s.surfaceId), ['a', 'b'], 'la transcription lue n’est pas modifiée');
assert.equal(replaceSurface(turns, 'z', { surfaceId: 'c' }), null);
assert.equal(replaceSurface(null, 'a', {}), null);

// Les nouveaux composants sont pris en charge, chacun dans son catalogue.
const surfaceKex = { catalogId: KEX_CATALOG };
assert.ok(isSupported({ component: 'HopTimeline' }, surfaceKex));
assert.ok(isSupported({ component: 'Freshness' }, surfaceKex));
assert.ok(isSupported({ component: 'Button', '@catalogId': BASIC_CATALOG }, surfaceKex));
assert.ok(!isSupported({ component: 'Button' }, surfaceKex), 'Button n’est pas du catalogue Argos Supervisor');

// Heures : illisible vaut null (jamais « 01/01/1970 »), lisible suit l'heure locale.
assert.equal(formatTimestamp(null), null);
assert.equal(formatTimestamp('1765188000000'), null);
assert.equal(formatTimestamp(1765188000123), new Date(1765188000123).toLocaleString('fr-FR', {
  day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', fractionalSecondDigits: 3 }));
assert.match(formatTimestamp(1765188000123), /123/);
assert.equal(formatClock('pas une date'), null);
assert.equal(formatClock(undefined), null);
assert.match(formatClock('2026-12-08T10:15:30Z'), /^\d{2}:\d{2}:30$/);

// Le catalogue Argos Supervisor du serveur déclare tout ce que la console dessine sous son identifiant.
const catalog = JSON.parse(await readFile(new URL('../../main/resources/a2ui/catalogs/kex/v1/catalog.json', import.meta.url), 'utf8'));
for (const name of ['Title', 'StatusBadge', 'MeasuredValue', 'CoverageBanner', 'DataTable', 'HopTimeline', 'TimeSeries', 'ExternalLink', 'Freshness']) {
  assert.ok(catalog.components[name], `${name} déclaré dans le catalogue`);
}

// ── Courbes ──

// Une absence reste une absence : ni point à zéro, ni repère d'axe faussé.
const points = [{ at: 2, value: 5 }, { at: 1, value: null }, { at: 3, value: 'x' }, { at: 'y', value: 9 }];
const curve = timeSeries([{ label: 'Mesuré', points }], [], 'line');
assert.deepEqual(curve.series[0].points, [{ at: 1, value: null }, { at: 2, value: 5 }, { at: 3, value: null }]);
assert.deepEqual(curve.domain, { min: 0, max: 10, start: 1, end: 3 }, 'une valeur seule est au milieu de son axe');
assert.equal(timeSeries([{ points: [{ at: 1, value: null }] }], [], 'line'), null, 'aucun point mesuré, aucune courbe');
assert.equal(timeSeries(undefined, undefined, 'bar'), null);
// Des barres partent de zéro ; que des zéros reste une mesure, pas un graphique vide.
assert.equal(timeSeries([{ points: [{ at: 1, value: 90 }, { at: 2, value: 100 }] }], [], 'bar').domain.min, 0);
assert.deepEqual(timeSeries([{ points: [{ at: 1, value: 0 }] }], [], 'bar').domain, { min: 0, max: 1, start: 1, end: 1 });
// La bande compte dans l'échelle, sauf ses points illisibles.
const banded = timeSeries([{ style: 'projected', points: [{ at: 1, value: 5 }] }],
  [{ at: 1, low: 1, high: 9 }, { at: 2, low: null, high: 99 }], 'line');
assert.deepEqual([banded.domain.min, banded.domain.max, banded.band.length, banded.series[0].projected], [1, 9, 1, true]);
assert.equal(formatMagnitude(0.0004), '0,0004', 'un petit taux ne s’affiche pas 0');
assert.equal(formatMagnitude(0), '0');
assert.equal(formatMagnitude(1234.5).replace(/\s/g, ' '), '1 234,5');
assert.equal(formatAxis('x'), '—');
