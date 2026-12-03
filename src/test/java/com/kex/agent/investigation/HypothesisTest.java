// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HypothesisTest {
    // L'exemple du §5.3 de docs/EVOLUTION-3-AIOPS-ROADMAP.md, tel quel.
    private static final String EXAMPLE = """
            {
              "hypothesis_id": "HYP-02",
              "statement": "Saturation du pool de connexions PostgreSQL provoquant une hausse du consumer lag",
              "status": "CONFIRMED",
              "confidence_score": 0.91,
              "time_window": "2026-12-03T07:50:00Z/2026-12-03T08:15:00Z",
              "supporting_evidence": [
                { "evidence_id": "EV-104", "source": "prometheus", "tool": "obs.query_metrics",
                  "query": "pg_stat_activity_count{db='orders',state='active'}",
                  "observation": "Saturation à 100/100 connexions actives dès 07:54Z (baseline: 18)" }
              ],
              "refuting_evidence": [],
              "alternative_ruled_out": [ { "hypothesis_id": "HYP-01", "reason": "Pods sains, aucun redémarrage" } ],
              "missing_checks": []
            }""";

    private static Evidence evidence() {
        return new Evidence("EV-1", "pg", "db.get_active_locks", null, "PID 48291 bloque 64 sessions");
    }

    @Test
    void lExempleDeLaFeuilleDeRouteSeLitEtSEcritEnSnakeCase() throws Exception {
        for (var read : List.<ThrowingRead>of(
                json -> new ObjectMapper().readValue(json, Hypothesis.class),
                json -> tools.jackson.databind.json.JsonMapper.builder().build().readValue(json, Hypothesis.class))) {
            Hypothesis hypothesis = read.apply(EXAMPLE);
            assertThat(hypothesis.status()).isEqualTo(HypothesisStatus.CONFIRMED);
            assertThat(hypothesis.confidenceScore()).isEqualTo(0.91);
            assertThat(hypothesis.supportingEvidence()).extracting(Evidence::tool).containsExactly("obs.query_metrics");
            assertThat(hypothesis.alternativeRuledOut()).extracting(Hypothesis.RuledOut::hypothesisId).containsExactly("HYP-01");
        }
        Hypothesis hypothesis = new ObjectMapper().readValue(EXAMPLE, Hypothesis.class);
        // Jackson 2 (le reste du dépôt) et Jackson 3 (Spring MVC) écrivent les mêmes noms.
        String jackson2 = new ObjectMapper().writeValueAsString(hypothesis);
        String jackson3 = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(hypothesis);
        for (String json : List.of(jackson2, jackson3)) {
            assertThat(json).contains("\"hypothesis_id\"", "\"confidence_score\"", "\"supporting_evidence\"",
                    "\"alternative_ruled_out\"", "\"missing_checks\"", "\"evidence_id\"").doesNotContain("supportingEvidence");
        }
    }

    @Test
    void unScoreNonCalculeResteAbsentEtLesListesNeSontJamaisNulles() {
        var hypothesis = new Hypothesis("HYP-1", "Énoncé", HypothesisStatus.PROPOSED, null, null, null, null, null, null);
        assertThat(hypothesis.confidenceScore()).isNull();
        assertThat(hypothesis.supportingEvidence()).isEmpty();
        assertThat(hypothesis.refutingEvidence()).isEmpty();
        assertThat(hypothesis.alternativeRuledOut()).isEmpty();
        assertThat(hypothesis.missingChecks()).isEmpty();
    }

    @Test
    void uneConfirmationSansScoreNiPreuveEstRefusee() {
        assertThatThrownBy(() -> new Hypothesis("HYP-1", "x", HypothesisStatus.CONFIRMED, null, null,
                List.of(evidence()), null, null, null)).hasMessageContaining("score calculé");
        assertThatThrownBy(() -> new Hypothesis("HYP-1", "x", HypothesisStatus.CONFIRMED, 0.9, null,
                List.of(), null, null, null)).hasMessageContaining("preuves");
        assertThat(new Hypothesis("HYP-1", "x", HypothesisStatus.CONFIRMED, 0.9, null, List.of(evidence()),
                null, null, null).status()).isEqualTo(HypothesisStatus.CONFIRMED);
    }

    @Test
    void uneRefutationSansPreuveContraireEstRefusee() {
        assertThatThrownBy(() -> new Hypothesis("HYP-1", "x", HypothesisStatus.REFUTED, null, null, null,
                List.of(), null, null)).hasMessageContaining("réfute");
        assertThat(new Hypothesis("HYP-1", "x", HypothesisStatus.REFUTED, null, null, null, List.of(evidence()),
                null, null).refutingEvidence()).hasSize(1);
    }

    @Test
    void lesChampsObligatoiresEtLesBornesSontVerifies() {
        assertThatThrownBy(() -> new Hypothesis(" ", "x", HypothesisStatus.PROPOSED, null, null, null, null, null, null))
                .hasMessageContaining("identifiant");
        assertThatThrownBy(() -> new Hypothesis("H", null, HypothesisStatus.PROPOSED, null, null, null, null, null, null))
                .hasMessageContaining("énoncé");
        assertThatThrownBy(() -> new Hypothesis("H", "x", null, null, null, null, null, null, null))
                .hasMessageContaining("statut");
        for (double invalid : new double[] { -0.1, 1.01, Double.NaN }) {
            assertThatThrownBy(() -> new Hypothesis("H", "x", HypothesisStatus.SUPPORTED, invalid, null, null, null,
                    null, null)).hasMessageContaining("entre 0 et 1");
        }
        assertThatThrownBy(() -> new Evidence("E", "s", " ", null, "o")).hasMessageContaining("outil");
        assertThatThrownBy(() -> new Evidence("E", "s", "t", null, null)).hasMessageContaining("observation");
        assertThatThrownBy(() -> new Hypothesis.RuledOut("HYP-1", " ")).hasMessageContaining("pourquoi");
        assertThatThrownBy(() -> new Hypothesis.RuledOut(null, "r")).hasMessageContaining("pourquoi");
    }

    @FunctionalInterface
    private interface ThrowingRead {
        Hypothesis apply(String json) throws Exception;
    }
}
