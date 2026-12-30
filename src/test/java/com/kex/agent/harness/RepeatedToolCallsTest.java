// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

import com.kex.agent.agent.ToolCallRecorder;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import static org.assertj.core.api.Assertions.assertThat;

class RepeatedToolCallsTest {

    private final AtomicInteger executed = new AtomicInteger();
    private final ToolCallRecorder recorder = new ToolCallRecorder();
    private final ToolContext context = new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, recorder));

    private String call(String input, IntFunction<String> result) {
        return ToolCallRecorder.timed(context, "kex_topics", input, () -> result.apply(executed.incrementAndGet()));
    }

    @Test
    void une_boucle_est_signalee_puis_coupee() {
        IntFunction<String> same = n -> "{\"observedAt\":\"2026-12-30T09:00:0" + n + "Z\",\"topics\":3}";

        assertThat(call("{}", same)).doesNotContain("Même appel");
        assertThat(call("{}", same)).doesNotContain("Même appel");
        assertThat(call("{}", same)).contains("topics").contains("Même appel, même résultat, 3 fois");
        call("{}", same);
        for (int i = 0; i < 10; i++) {
            assertThat(call("{}", same)).startsWith("[Appel non exécuté").doesNotContain("observedAt");
        }

        assertThat(executed).hasValue(4);
        // Un appel non exécuté n'est pas une preuve : il ne figure pas parmi les outils de la réponse.
        assertThat(recorder.calls()).hasSize(4);
    }

    @Test
    void une_boucle_a_deux_outils_est_vue_aussi() {
        for (int i = 0; i < 4; i++) {
            call("{\"a\":1}", n -> "un");
            call("{\"a\":2}", n -> "deux");
        }

        assertThat(call("{\"a\":1}", n -> "un")).startsWith("[Appel non exécuté");
        assertThat(executed).hasValue(8);
    }

    @Test
    void un_resultat_qui_change_laisse_suivre_un_travail() {
        for (int i = 0; i < 12; i++) {
            assertThat(call("{}", n -> "avancement " + n)).isEqualTo("avancement " + (i + 1));
        }
    }

    @Test
    void sans_arguments_connus_rien_n_est_compare() {
        for (int i = 0; i < 6; i++) {
            assertThat(call(null, n -> "pareil")).isEqualTo("pareil");
        }
    }
}
