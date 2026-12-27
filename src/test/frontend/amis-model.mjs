// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
import assert from 'node:assert/strict';
import {
  PROMQL_PRESETS,
  badgeForHealth,
  badgeForReconciliation,
  badgeForSuppression,
  buildMonitoringHash,
  dslStepState,
  evaluateFourEyesPromotion,
  formatOutboxLag,
  summarizePromqlResult,
} from '../../main/resources/static/assets/amis-model.js';

// 1. Badges santé, réconciliation et suppression
assert.equal(badgeForHealth('UP').tone, 'ok');
assert.equal(badgeForHealth('DOWN').tone, 'danger');
assert.equal(badgeForReconciliation('CONFIRMED_PUSH_PULL').tone, 'ok');
assert.equal(badgeForReconciliation('MISMATCH').tone, 'danger');
assert.equal(badgeForSuppression('SILENCED').tone, 'pending');
assert.equal(badgeForSuppression('INHIBITED').tone, 'pending');

// 2. Stepper DSL et règle des quatre yeux (§15 / §20.3)
assert.equal(dslStepState('SHADOW', 'DRAFT'), 'done');
assert.equal(dslStepState('SHADOW', 'SHADOW'), 'current');
assert.equal(dslStepState('SHADOW', 'ACTIVE'), 'upcoming');

const shadowDef = { status: 'SHADOW', createdBy: 'alice' };
assert.equal(evaluateFourEyesPromotion(shadowDef, 'alice', true).allowed, false);
assert.match(evaluateFourEyesPromotion(shadowDef, 'alice', true).reason, /quatre yeux/);
assert.equal(evaluateFourEyesPromotion(shadowDef, 'bob', false).allowed, false);
assert.equal(evaluateFourEyesPromotion(shadowDef, 'bob', true).allowed, true);

// 3. Lag outbox
assert.equal(formatOutboxLag(0, 0).tone, 'ok');
assert.equal(formatOutboxLag(5, 12).tone, 'warn');
assert.equal(formatOutboxLag(12, 95).tone, 'danger');
assert.match(formatOutboxLag(12, 95).text, /1 min 35 s/);

// 4. Synthèse PromQL : jamais NaN -> 0, troncature explicite
assert.ok(PROMQL_PRESETS.length >= 4);
const summary = summarizePromqlResult({
  truncated: true,
  warnings: ['high-cardinality'],
  series: [
    { metric: { job: 'orders' }, value: 0.995 },
    { metric: { job: 'billing' }, value: null },
  ],
});
assert.equal(summary.truncated, true);
assert.equal(summary.emptyOrNanCount, 1);
assert.match(summary.lines[0], /0\.995/);
assert.match(summary.lines[1], /NaN \/ vide/);

// 5. URL partageables avec filtres
assert.equal(buildMonitoringHash('sources', {}), '#/monitoring');
assert.equal(
  buildMonitoringHash('alerts', { status: 'FIRING', severity: 'CRITICAL', sourceKey: '' }),
  '#/monitoring?onglet=alerts&status=FIRING&severity=CRITICAL',
);

console.log('✓ amis-model.mjs : tous les contrôles UI/UX AMIS passent');
