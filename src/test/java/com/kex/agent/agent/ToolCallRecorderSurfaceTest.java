// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import reactor.core.publisher.Sinks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolCallRecorderSurfaceTest {

    private static final AgentEvent.Surface VIEW = new AgentEvent.Surface("kex_consumer_lag", "kex_s1",
            List.of(Map.of("version", "1.0")));

    private static List<AgentEvent> run(SurfaceComposer composer, java.util.function.Supplier<String> call) {
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        var recorder = new ToolCallRecorder(sink, null, composer);
        var context = new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, recorder));
        try {
            ToolCallRecorder.timed(context, "kex_consumer_lag", call);
        }
        catch (RuntimeException expected) {
            // Un outil en échec : l'enregistrement a quand même lieu.
        }
        sink.tryEmitComplete();
        return sink.asFlux().collectList().block();
    }

    @Test
    void la_vue_suit_l_appel_d_outil_qu_elle_met_en_forme() {
        List<AgentEvent> events = run(outcome -> Optional.of(VIEW), () -> "{\"data\":{}}");

        assertThat(events).hasSize(3);
        assertThat(events.get(0)).isInstanceOf(AgentEvent.ToolStart.class);
        assertThat(events.get(1)).isInstanceOf(AgentEvent.ToolCall.class);
        assertThat(events.get(2)).isSameAs(VIEW);
    }

    @Test
    void un_outil_en_echec_n_a_pas_de_vue() {
        AtomicInteger asked = new AtomicInteger();
        List<AgentEvent> events = run(outcome -> {
            asked.incrementAndGet();
            return Optional.of(VIEW);
        }, () -> { throw new IllegalStateException("MCP indisponible"); });

        assertThat(events).noneMatch(AgentEvent.Surface.class::isInstance);
        assertThat(asked).hasValue(0);
    }

    @Test
    void une_vue_qui_echoue_a_se_composer_ne_fait_pas_tomber_l_echange() {
        List<AgentEvent> events = run(outcome -> { throw new IllegalArgumentException("forme inattendue"); },
                () -> "{}");

        assertThat(events).hasSize(2).noneMatch(AgentEvent.Surface.class::isInstance);
    }

    @Test
    void sans_flux_la_vue_est_gardee_pour_la_reponse_bloquante() {
        var recorder = new ToolCallRecorder(null, null, outcome -> Optional.of(VIEW));
        var context = new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, recorder));

        ToolCallRecorder.timed(context, "kex_consumer_lag", () -> "{}");

        assertThat(recorder.surfaces()).containsExactly(VIEW);
        assertThat(new ToolCallRecorder().surfaces()).isEmpty();
    }

    @Test
    void sans_composeur_le_flux_reste_celui_d_avant() {
        assertThat(run(null, () -> "{}")).hasSize(2);
    }

    @Test
    void le_composeur_recoit_les_arguments_et_l_espace_de_l_appel() {
        var seen = new java.util.concurrent.atomic.AtomicReference<SurfaceComposer.ToolOutcome>();
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        var recorder = new ToolCallRecorder(sink, null, outcome -> {
            seen.set(outcome);
            return Optional.empty();
        });
        var context = new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, recorder, "kex.owner", "equipe-a"));

        ToolCallRecorder.timed(context, "kex_consumer_lag", "{\"topic\":\"t\"}", () -> "{}");

        assertThat(seen.get()).isEqualTo(new SurfaceComposer.ToolOutcome("kex_consumer_lag", "{\"topic\":\"t\"}", "{}",
                "equipe-a"));
    }

    @Test
    void un_resultat_seul_se_compose_sans_arguments_ni_espace() {
        var seen = new java.util.concurrent.atomic.AtomicReference<SurfaceComposer.ToolOutcome>();
        SurfaceComposer composer = outcome -> {
            seen.set(outcome);
            return Optional.empty();
        };
        composer.compose("t", "{}");
        assertThat(seen.get()).isEqualTo(new SurfaceComposer.ToolOutcome("t", null, "{}", null));
    }

    @Test
    void la_vue_porte_ses_messages_en_copie() {
        var messages = new java.util.ArrayList<Map<String, Object>>(List.of(Map.of("version", "1.0")));
        var surface = new AgentEvent.Surface("t", "s", messages);
        messages.clear();

        assertThat(surface.messages()).hasSize(1);
        assertThatThrownBy(() -> surface.messages().add(Map.of())).isInstanceOf(UnsupportedOperationException.class);
    }
}
