// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.kex.agent.config.LlmRoutingProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PromotionGateTest {

    @Test
    void rejette_zero_fix_p8_regression_heldout_latence_et_passe_unique_puis_accepte_un_candidat_valide() {
        var cfg = PromotionGate.Config.DEFAULT;

        // 1. Gain insuffisant
        var flat = new PromotionGate.Candidate(0.50, 0.505, 0.90, 0.90, List.of("t1"), List.of("t1"), 120.0, 2, "prompt");
        assertThat(PromotionGate.evaluate(flat, cfg).accepted()).isFalse();
        assertThat(PromotionGate.evaluate(flat, cfg).rejectReason()).contains("gain cible");

        // 2. Zero-fix prediction mismatch (P8)
        var zeroFix = new PromotionGate.Candidate(0.40, 0.55, 0.90, 0.90, List.of("lag-alert"), List.of("unrelated"), 120.0, 2, "prompt");
        assertThat(PromotionGate.evaluate(zeroFix, cfg).accepted()).isFalse();
        assertThat(PromotionGate.evaluate(zeroFix, cfg).rejectReason()).contains("zero-fix");

        // 3. Régression held-out
        var forgetting = new PromotionGate.Candidate(0.40, 0.55, 0.90, 0.84, List.of("lag-alert"), List.of("lag-alert"), 120.0, 2, "prompt");
        assertThat(PromotionGate.evaluate(forgetting, cfg).accepted()).isFalse();
        assertThat(PromotionGate.evaluate(forgetting, cfg).rejectReason()).contains("held-out");

        // 4. Budget latence p95 dépassé
        var slow = new PromotionGate.Candidate(0.40, 0.55, 0.90, 0.90, List.of("lag-alert"), List.of("lag-alert"), 3200.0, 2, "prompt");
        assertThat(PromotionGate.evaluate(slow, cfg).accepted()).isFalse();
        assertThat(PromotionGate.evaluate(slow, cfg).rejectReason()).contains("latence p95");

        // 5. Nombre de passes insuffisant
        var onePass = new PromotionGate.Candidate(0.40, 0.55, 0.90, 0.90, List.of("lag-alert"), List.of("lag-alert"), 120.0, 1, "prompt");
        assertThat(PromotionGate.evaluate(onePass, cfg).accepted()).isFalse();
        assertThat(PromotionGate.evaluate(onePass, cfg).rejectReason()).contains("passes confirmées");

        // 6. Candidat satisfaisant les 5 invariants
        var good = new PromotionGate.Candidate(0.40, 0.55, 0.90, 0.90, List.of("lag-alert"), List.of("lag-alert"), 120.0, 2, "prompt");
        PromotionGate.Decision decision = SelfImprovementMemory.evaluatePromotion(good, null);
        assertThat(decision.accepted()).isTrue();
        assertThat(decision.rejectReason()).isNull();
        assertThat(decision.realizedPredictedFixes()).containsExactly("lag-alert");
    }

    @Test
    void classe_les_causes_d_echec_et_valide_la_configuration() {
        assertThat(SelfImprovementMemory.classifyFailure("donnée périmée", true, 2, false))
                .isEqualTo(PromotionGate.FailureClass.STALE_CONTRADICTION);
        assertThat(PromotionGate.classifyFailure("sortie tronquée JSON", true, 2, false))
                .isEqualTo(PromotionGate.FailureClass.INTERFACE_CONTRACT);
        assertThat(PromotionGate.classifyFailure("clôture prématurée", true, 2, false))
                .isEqualTo(PromotionGate.FailureClass.COMPLETION_GATE);
        assertThat(PromotionGate.classifyFailure("plafond modèle 4B", true, 2, false))
                .isEqualTo(PromotionGate.FailureClass.POLICY_CEILING);
        assertThat(PromotionGate.classifyFailure("souvenir absent", false, 2, false))
                .isEqualTo(PromotionGate.FailureClass.RETRIEVAL_MISS);
        assertThat(PromotionGate.classifyFailure("trop d'éléments", true, 6, false))
                .isEqualTo(PromotionGate.FailureClass.CONTEXT_DILUTION);
        assertThat(PromotionGate.classifyFailure("autre cause", true, 1, false))
                .isEqualTo(PromotionGate.FailureClass.UNKNOWN);

        assertThatThrownBy(() -> new PromotionGate.Config(-0.1, 0.01, 100, 2, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PromotionGate.Config(0.01, -0.1, 100, 2, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PromotionGate.Config(0.01, 0.01, 0, 2, true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PromotionGate.Config(0.01, 0.01, 100, 0, true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void resout_le_palier_de_capacite_par_tache_dans_le_routage_modele() {
        var smallCap = new LlmRoutingProperties.Capabilities(true, true, true, 8192, LlmRoutingProperties.CapabilityTier.SMALL_LOCAL);
        var frontierCap = new LlmRoutingProperties.Capabilities(true, true, true, 200000, LlmRoutingProperties.CapabilityTier.FRONTIER);
        var local = new LlmRoutingProperties.Endpoint(LlmRoutingProperties.Provider.OLLAMA, "http://localhost:11434/v1",
                null, "gemma-4-e4b-it", Duration.ofSeconds(30), 2048, 0.1, smallCap, Map.of());
        var cloud = new LlmRoutingProperties.Endpoint(LlmRoutingProperties.Provider.ANTHROPIC, "https://api.anthropic.com",
                "sk-test", "claude-opus-5", Duration.ofSeconds(30), 4096, 0.1, frontierCap, Map.of());
        var routing = new LlmRoutingProperties(true, false, Map.of("local", local, "cloud", cloud),
                Map.of(LlmRoutingProperties.Task.CHAT, List.of("local"),
                        LlmRoutingProperties.Task.REASONING, List.of("cloud")));

        assertThat(routing.primaryTier(LlmRoutingProperties.Task.CHAT)).isEqualTo(LlmRoutingProperties.CapabilityTier.SMALL_LOCAL);
        assertThat(routing.primaryTier(LlmRoutingProperties.Task.REASONING)).isEqualTo(LlmRoutingProperties.CapabilityTier.FRONTIER);
        assertThat(routing.primaryTier(LlmRoutingProperties.Task.DIAGNOSTIC)).isEqualTo(LlmRoutingProperties.CapabilityTier.SMALL_LOCAL);
        assertThat(LlmRoutingProperties.CapabilityTier.SMALL_LOCAL.includeNegativeWarnings()).isFalse();
        assertThat(LlmRoutingProperties.CapabilityTier.FRONTIER.includeNegativeWarnings()).isTrue();
    }
}
