// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const source = await readFile(new URL('../../main/resources/static/assets/business.js', import.meta.url), 'utf8');
const { businessFacts, criticalityRank, deadlineStatus } =
  await import('data:text/javascript;base64,' + Buffer.from(source).toString('base64'));

const now = Date.parse('2026-12-03T08:18:00Z');
const business = { criticality: 'CRITICAL', deadline: '10:00', deadlineAt: '2026-12-03T09:00:00Z', impact: 'Commandes non expédiées' };

assert.equal(deadlineStatus(business, now).text, 'Échéance 10:00 : il reste 42 min');
assert.equal(deadlineStatus(business, Date.parse('2026-12-03T07:30:00Z')).text, 'Échéance 10:00 : il reste 1 h 30');
// Passée décrit l'heure, pas le travail : l'agent ne sait pas si le lot a été livré.
const late = deadlineStatus(business, Date.parse('2026-12-03T11:00:00Z'));
assert.deepEqual(late, { passed: true, text: 'Échéance 10:00 passée depuis 2 h' });
assert.equal(deadlineStatus({ deadline: null, deadlineAt: null }, now), null);

assert.deepEqual(businessFacts(business, now).map((fact) => fact.text),
  ['Criticité Critique', 'Échéance 10:00 : il reste 42 min', 'Impact déclaré : Commandes non expédiées']);
assert.deepEqual(businessFacts(undefined), [], 'rien de déclaré : rien d’inventé');
assert.deepEqual(businessFacts({ criticality: null, impact: 'x' }).map((fact) => fact.kind), ['impact']);

assert.ok(criticalityRank({ criticality: 'CRITICAL' }) < criticalityRank({ criticality: 'LOW' }));
assert.ok(criticalityRank({ criticality: 'LOW' }) < criticalityRank(undefined), 'non déclarée après les déclarées');
console.log('✓ contexte métier : criticité, échéance et impact déclarés');
