// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;

import static org.assertj.core.api.Assertions.assertThat;

class ModelUsageMeterTest {

    private final ModelUsageMeter meter = new ModelUsageMeter();

    private static Usage usage(int prompt, Object nativeUsage, Long read, Long write) {
        return new DefaultUsage(prompt, 10, prompt + 10, nativeUsage, read, write);
    }

    private static com.anthropic.models.messages.Usage anthropic() {
        return org.mockito.Mockito.mock(com.anthropic.models.messages.Usage.class);
    }

    @Test
    void le_contexte_est_celui_du_dernier_appel_et_non_la_somme_des_tours() {
        meter.accept(usage(20_000, null, 0L, null));
        meter.accept(usage(24_000, null, 20_000L, null));

        assertThat(meter.complete(new AgentUsage(44_000, 20)))
                .isEqualTo(new AgentUsage(44_000, 20, 24_000, 44_000, 20_000));
    }

    @Test
    void chez_anthropic_le_cache_s_ajoute_a_l_entree_et_chez_openai_il_y_est_deja() {
        meter.accept(usage(500, anthropic(), 9_000L, 500L));
        assertThat(meter.complete(new AgentUsage(500, 10)))
                .isEqualTo(new AgentUsage(500, 10, 10_000, 10_000, 9_000));

        assertThat(ModelUsageMeter.sent(usage(10_000, "autre fournisseur", 9_000L, null))).isEqualTo(10_000);
    }

    @Test
    void un_seul_appel_muet_sur_le_cache_rend_la_part_inconnue_et_non_nulle() {
        meter.accept(usage(1_000, null, 800L, null));
        meter.accept(usage(1_200, null, null, null));

        AgentUsage completed = meter.complete(new AgentUsage(2_200, 20));
        assertThat(completed.cachedTokens()).isNull();
        assertThat(completed.contextTokens()).isEqualTo(1_200);
    }

    @Test
    void sans_releve_rien_n_est_invente() {
        meter.accept(null);
        meter.accept(new EmptyUsage());
        meter.accept(usage(0, null, 0L, null));

        AgentUsage raw = new AgentUsage(12, 3);
        assertThat(meter.complete(raw)).isSameAs(raw);
        assertThat(meter.complete(null)).isNull();
    }
}
