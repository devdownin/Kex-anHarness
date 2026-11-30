// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { formatCriteriaSummary, STAGE_STEPS, stageIndex } from '../../main/resources/static/assets/user-missions.js';

assert.deepEqual(
  STAGE_STEPS.map((s) => s.key),
  ['FRAMED', 'COLLECTING', 'READY_FOR_REVIEW', 'VERIFIED'],
);
assert.equal(stageIndex('FRAMED'), 0);
assert.equal(stageIndex('READY_FOR_REVIEW'), 2);
assert.equal(stageIndex('VERIFIED'), 3);
assert.equal(stageIndex('UNKNOWN_STAGE'), 0);

assert.equal(formatCriteriaSummary(null), 'Aucun critère évalué');
assert.equal(
  formatCriteriaSummary({
    satisfiedCount: 3,
    totalCount: 4,
    criteria: [
      { code: 'TOOLS_OBSERVED', satisfied: true },
      { code: 'UNCERTAINTIES_STATED', satisfied: true },
      { code: 'NEXT_ACTION_CLEAR', satisfied: true },
      { code: 'HUMAN_VERIFIED', satisfied: false },
    ],
  }),
  '3 / 4 critères vérifiés',
);

const appHtml = readFileSync(join(import.meta.dirname, '../../main/resources/static/app/index.html'), 'utf8');
assert.ok(appHtml.includes('data-page="missions"'), 'la navigation utilisateur doit inclure Missions');
assert.ok(appHtml.includes('id="mission-badges"'), 'la vue Missions doit afficher les badges collectifs');
assert.ok(appHtml.includes('id="mission-start-dialog"'), 'la modale de cadrage de mission doit exister');

console.log('✓ missions utilisateur : étapes, critères transparents et vue /app');
