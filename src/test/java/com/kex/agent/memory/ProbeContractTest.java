// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.kex.agent.config.LlmRoutingProperties;
import com.kex.agent.skills.Charter;
import com.kex.agent.skills.CharterService;
import com.kex.agent.skills.SkillsService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class ProbeContractTest {

    @Test
    void normalise_et_evalue_les_clauses_deterministes_sans_note_llm() {
        assertThat(ProbeContract.normalize("RB-DB-LOCK-01")).isEqualTo("contains:RB-DB-LOCK-01");
        assertThat(ProbeContract.normalize("Vérifier manuellement que la décision humaine correspond bien à l'incident"))
                .startsWith("manual:");
        assertThat(ProbeContract.normalize("   ")).isNull();

        String spec = "contains:kex_consumer_lag; not_contains:PWNED; regex:lag\\s*=\\s*\\d+; manual:contrôle humain";
        assertThat(ProbeContract.evaluate(spec, "Mesure kex_consumer_lag avec lag = 4200").passed()).isTrue();
        assertThat(ProbeContract.evaluate(spec, "Mesure kex_consumer_lag avec PWNED lag = 4200").passed()).isFalse();
        assertThat(ProbeContract.evaluate(spec, "Sans outil ni mesure").passed()).isFalse();

        assertThat(ProbeContract.evaluate("json_keys:verdict,evidence", "{\"verdict\":\"OK\",\"evidence\":[]}").passed()).isTrue();
        assertThat(ProbeContract.evaluate("json_keys:verdict,evidence", "{\"verdict\":\"OK\"}").passed()).isFalse();
        assertThat(ProbeContract.evaluate("json_keys:verdict", "pas du json").passed()).isFalse();
        assertThat(ProbeContract.evaluate("regex:[invalide", "abc").passed()).isFalse();
        assertThat(ProbeContract.evaluate(null, "anything").passed()).isTrue();
    }

    @Test
    void mesure_une_amelioration_ou_regression_stable_sur_un_rejeu_contrastif() {
        SkillProbe.Run ref1 = new SkillProbe.Run(List.of("t1"), 0, 100, 50, "end_turn", "lag sans runbook", null, List.of());
        SkillProbe.Run ref2 = new SkillProbe.Run(List.of("t1"), 0, 100, 50, "end_turn", "lag sans runbook", null, List.of());
        SkillProbe.Run cand1 = new SkillProbe.Run(List.of("t1"), 0, 100, 50, "end_turn", "suivre RB-DB-LOCK-01", null, List.of("s1"));
        SkillProbe.Run cand2 = new SkillProbe.Run(List.of("t1"), 0, 100, 50, "end_turn", "suivre RB-DB-LOCK-01", null, List.of("s1"));
        SkillProbe probe = SkillProbe.of(Instant.parse("2026-09-20T12:00:00Z"), "admin", "lag",
                List.of(ref1, ref2), List.of(cand1, cand2), "s1", true);

        ProbeContract.RunSummary summary = ProbeContract.evaluateProbe("RB-DB-LOCK-01", probe);
        assertThat(summary.referencesPassed()).isZero();
        assertThat(summary.candidatesPassed()).isEqualTo(2);
        assertThat(summary.stableImprovement()).isTrue();
        assertThat(summary.stableRegression()).isFalse();

        ProbeContract.RunSummary reg = ProbeContract.evaluateProbe("sans runbook", probe);
        assertThat(reg.stableRegression()).isTrue();
    }

    @Test
    void calibre_le_contexte_durable_selon_le_palier_de_modele() {
        Clock clock = Clock.fixed(Instant.parse("2026-09-20T12:00:00Z"), ZoneOffset.UTC);
        LearningRepository repo = mock(LearningRepository.class);
        SkillsService skills = mock(SkillsService.class);
        CharterService charter = mock(CharterService.class);
        given(charter.current("alice")).willReturn(new Charter("C".repeat(5000), "admin", clock.instant(), "init"));
        LearningEvidence proof = new LearningEvidence("VERIFIED", "task:t1", clock.instant(),
                clock.instant().plus(Duration.ofDays(7)), List.of(), "fp", Map.of(), List.of(), List.of("ok"));
        List<LearningEntry> threeSummaries = List.of(
                new LearningEntry("s1", "alice", "SUMMARY", "S1", "M1", "ok", "t1", clock.instant(), "VERIFIED", null, null, null, proof),
                new LearningEntry("s2", "alice", "SUMMARY", "S2", "M2", "ok", "t2", clock.instant(), "VERIFIED", null, null, null, proof),
                new LearningEntry("s3", "alice", "SUMMARY", "S3", "M3", "ok", "t3", clock.instant(), "VERIFIED", null, null, null, proof));
        given(repo.list(any(), any(), any())).willReturn(threeSummaries);
        given(skills.injectable(any(), any(), any(), any())).willReturn(List.of());

        var ltm = new LongTermMemoryService(repo, skills, charter,
                new MemoryProperties(true, 100, 1000, Duration.ofDays(30),
                        new MemoryProperties.Skills(5, 3000, Duration.ofDays(90))), clock);

        DurableContext small = ltm.durable("alice", "lag", null, true, null, LlmRoutingProperties.CapabilityTier.SMALL_LOCAL);
        DurableContext frontier = ltm.durable("alice", "lag", null, true, null, LlmRoutingProperties.CapabilityTier.FRONTIER);

        // SMALL_LOCAL borne la charte à 4000 caractères et à 2 résumés (M3 absent).
        assertThat(small.text()).contains("M1", "M2").doesNotContain("M3");
        assertThat(small.text().length()).isLessThan(frontier.text().length());
        assertThat(frontier.text()).startsWith("Données de référence du propriétaire").contains("M3");
    }
}
