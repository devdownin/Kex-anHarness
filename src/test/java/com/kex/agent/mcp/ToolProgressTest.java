// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.ToolCallRecorder;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import reactor.core.publisher.Sinks;

import static org.assertj.core.api.Assertions.assertThat;

class ToolProgressTest {

    private static ToolContext context(Sinks.Many<AgentEvent> sink) {
        return new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, new ToolCallRecorder(sink)));
    }

    @Test
    void une_notification_ne_rejoint_que_l_appel_qui_porte_son_jeton() {
        List<ToolProgress.Update> first = new ArrayList<>();
        List<ToolProgress.Update> second = new ArrayList<>();
        String finished;
        try (var a = ToolProgress.open(first::add); var b = ToolProgress.open(second::add)) {
            finished = ToolProgress.token(a.in(new ToolContext(Map.of("k", "v"))).getContext());
            ToolProgress.publish(finished, 1d, 4d, "lecture");
            ToolProgress.publish("inconnu", 2d, 4d, "ailleurs");
            ToolProgress.publish(null, 2d, 4d, "sans jeton");
            ToolProgress.publish(finished, null, 4d, "illisible");
            ToolProgress.publish(finished, 2d, 0d, "sans total");
        }
        ToolProgress.publish(finished, 3d, 4d, "trop tard");

        assertThat(first).containsExactly(new ToolProgress.Update(1, 4d, "lecture"),
                new ToolProgress.Update(2, null, "sans total"));
        assertThat(second).isEmpty();
    }

    @Test
    void sans_flux_rien_n_est_demande_au_serveur() {
        assertThat(ToolCallRecorder.progress(null, "t", note -> note)).isNull();
        assertThat(ToolCallRecorder.progress(context(null), "t", note -> note)).isNull();
        ToolContext untouched = new ToolContext(Map.of("k", "v"));
        try (var none = ToolProgress.open(null)) {
            assertThat(none.in(untouched)).isSameAs(untouched);
            assertThat(none.in(null)).isNull();
        }
    }

    @Test
    void un_serveur_bavard_est_ralenti_sauf_a_la_derniere_etape_et_son_texte_est_controle() {
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        var listener = ToolCallRecorder.progress(context(sink), "audit", note -> note.contains("secret") ? null : note);

        listener.accept(new ToolProgress.Update(1, 3d, " " + "x".repeat(300)));
        listener.accept(new ToolProgress.Update(2, 3d, "avalée"));
        listener.accept(new ToolProgress.Update(3, 3d, "un secret"));
        sink.tryEmitComplete();

        List<AgentEvent> events = sink.asFlux().collectList().block();
        assertThat(events).hasSize(2);
        assertThat(((AgentEvent.ToolProgress) events.get(0)).message()).hasSize(201).endsWith("…");
        assertThat(events.get(1)).isEqualTo(new AgentEvent.ToolProgress("audit", 3, 3d, null));
    }
}
