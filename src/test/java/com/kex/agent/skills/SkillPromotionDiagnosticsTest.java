// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.skills;

import java.time.Instant;
import java.util.List;

import com.kex.agent.harness.PromotionGate;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.SkillProbe;
import com.kex.agent.memory.SkillScope;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SkillPromotionDiagnosticsTest {

    private static final Instant NOW = Instant.parse("2026-10-01T12:00:00Z");

    @Test
    void sans_rejeu_le_diagnostic_refuse_et_reste_consultatif() {
        LearningEntry pending = pending("s-1", List.of());

        var check = SkillPromotionDiagnostics.evaluate(pending, List.of());

        assertThat(check.advisoryOnly()).isTrue();
        assertThat(check.probeCount()).isZero();
        assertThat(check.decision().accepted()).isFalse();
        assertThat(check.decision().rejectReason()).contains("aucun rejeu");
        assertThat(check.failureClass()).isEqualTo(PromotionGate.FailureClass.UNKNOWN);
    }

    @Test
    void un_rejeu_avec_contrat_deterministe_gagnant_sur_deux_passes_passe_la_porte() {
        SkillProbe.Run ref1 = new SkillProbe.Run(List.of("kex_lag"), 0, 100, 20, "end_turn", "lag ok", null, List.of());
        SkillProbe.Run ref2 = new SkillProbe.Run(List.of("kex_lag"), 0, 100, 20, "end_turn", "lag ok", null, List.of());
        SkillProbe.Run cand1 = new SkillProbe.Run(List.of("kex_lag", "db_locks"), 0, 110, 25, "end_turn",
                "verrou détecté sur orders pid=42", null, List.of("s-2"));
        SkillProbe.Run cand2 = new SkillProbe.Run(List.of("kex_lag", "db_locks"), 0, 110, 25, "end_turn",
                "verrou détecté sur orders pid=42", null, List.of("s-2"));

        SkillProbe probe = SkillProbe.of(NOW, "admin", "Diagnostiquer le lag orders",
                List.of(ref1, ref2), List.of(cand1, cand2), "s-2", true,
                new SkillProbe.Setting(List.of(), List.of(), List.of(), false),
                new SkillProbe.Provenance("openai", "gpt-5", "interface contract", List.of("db_locks")),
                "contains:verrou; regex:pid=\\d+");

        assertThat(probe.contractResult()).isNotNull();
        assertThat(probe.contractResult().stableImprovement()).isTrue();
        assertThat(probe.contractResult().referencesPassed()).isZero();
        assertThat(probe.contractResult().candidatesPassed()).isEqualTo(2);

        LearningEntry pending = pending("s-2", List.of(probe));
        var check = SkillPromotionDiagnostics.evaluate(pending, List.of());

        assertThat(check.advisoryOnly()).isTrue();
        assertThat(check.latestOutcome()).isEqualTo(SkillProbe.Outcome.STABLE_DIFFERENCE);
        assertThat(check.latestContract()).isEqualTo(probe.contractResult());
        assertThat(check.decision().accepted()).isTrue();
        assertThat(check.decision().targetDelta()).isEqualTo(1.0);
        assertThat(check.decision().realizedPredictedFixes()).containsExactly("db_locks");
        assertThat(check.failureClass()).isEqualTo(PromotionGate.FailureClass.INTERFACE_CONTRACT);
    }

    @Test
    void une_passe_unique_ou_un_precedent_rejete_est_signale_sans_jamais_bloquer_l_humain() {
        SkillProbe.Run ref = new SkillProbe.Run(List.of("kex_lag"), 1, 50, 10, "end_turn", "échec", "Timeout", List.of());
        SkillProbe.Run cand = new SkillProbe.Run(List.of("kex_lag"), 0, 50, 10, "end_turn", "ok", null, List.of("s-3"));
        SkillProbe probe = SkillProbe.of(NOW, "admin", "lag ?", List.of(ref), List.of(cand), "s-3", true);

        LearningEntry rejected = new LearningEntry("s-old", "ops", "SKILL", "Lag", "old", "ev",
                null, NOW, "REJECTED", "admin", NOW, "trop large");
        var check = SkillPromotionDiagnostics.evaluate(pending("s-3", List.of(probe)), List.of(rejected));

        assertThat(check.advisoryOnly()).isTrue();
        assertThat(check.rejectedPrecedentCount()).isEqualTo(1);
        assertThat(check.latestOutcome()).isEqualTo(SkillProbe.Outcome.CONFOUNDED);
        assertThat(check.decision().accepted()).isFalse();
        assertThat(check.failureClass()).isEqualTo(PromotionGate.FailureClass.STALE_CONTRADICTION);
    }

    private static LearningEntry pending(String id, List<SkillProbe> probes) {
        return new LearningEntry(id, "ops", "SKILL", "Diagnostiquer lag", "Lire db_locks", "preuve",
                null, NOW, "PENDING", null, null, null, null, SkillScope.DOMAIN, List.of("lag"), probes, 0, null);
    }
}
