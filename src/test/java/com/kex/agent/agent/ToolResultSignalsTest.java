// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ToolResultSignalsTest {

    @Test
    void lit_la_couverture_et_une_mesure_en_echec_meme_imbriquee() {
        var signals = ToolResultSignals.from("""
                {"coverage":{"stopReason":"TIME_BUDGET","topicsNotReached":["orders"]},
                 "groups":[{"lag":{"value":null,"measured":false,"reason":"timeout"}},{"lag":{"value":3,"measured":true}}]}
                """);

        assertThat(signals.stopReason()).isEqualTo("TIME_BUDGET");
        assertThat(signals.measured()).isFalse();
    }

    @Test
    void toutes_les_mesures_abouties_et_couverture_epuisee() {
        var signals = ToolResultSignals.from("{\"coverage\":{\"stopReason\":\"EXHAUSTED\"},\"lag\":{\"value\":0,\"measured\":true}}");

        assertThat(signals).isEqualTo(new ToolResultSignals("EXHAUSTED", true));
    }

    @Test
    void sans_enveloppe_ni_mesure_rien_nest_affirme() {
        assertThat(ToolResultSignals.from("{\"rows\":[1,2]}")).isEqualTo(ToolResultSignals.NONE);
        assertThat(ToolResultSignals.from("{\"coverage\":\"partielle\"}")).isEqualTo(ToolResultSignals.NONE);
        assertThat(ToolResultSignals.from("{\"coverage\":{\"stopReason\":\"INVENTÉ\"}}").stopReason()).isEqualTo("NOT_REPORTED");
        assertThat(ToolResultSignals.from("texte libre")).isEqualTo(ToolResultSignals.NONE);
        assertThat(ToolResultSignals.from("42")).isEqualTo(ToolResultSignals.NONE);
        assertThat(ToolResultSignals.from(" ")).isEqualTo(ToolResultSignals.NONE);
        assertThat(ToolResultSignals.from(null)).isEqualTo(ToolResultSignals.NONE);
        assertThat(ToolResultSignals.from(Integer.valueOf(3))).isEqualTo(ToolResultSignals.NONE);
        assertThat(ToolResultSignals.from("{\"a\":" + "[".repeat(40) + "{\"measured\":false}" + "]".repeat(40) + "}").measured())
                .isNull();
    }

    @Test
    void le_collecteur_porte_les_signaux_sur_chaque_appel() {
        var recorder = new ToolCallRecorder();
        var context = new org.springframework.ai.chat.model.ToolContext(java.util.Map.of(ToolCallRecorder.CONTEXT_KEY, recorder));

        ToolCallRecorder.timed(context, "kex_consumer_lag",
                () -> "{\"coverage\":{\"stopReason\":\"EXHAUSTED\"},\"verdict\":{\"measured\":false}}");

        assertThat(recorder.calls()).singleElement().satisfies(call -> {
            assertThat(call.stopReason()).isEqualTo("EXHAUSTED");
            assertThat(call.measured()).isFalse();
        });
    }
}
