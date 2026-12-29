// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.util.Map;

import com.kex.agent.config.LlmRoutingProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class ChatFeedbackControllerTest {

    private final MeterRegistry meters = new SimpleMeterRegistry();
    private MockMvcTester mvc;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void demarre() {
        LlmRoutingProperties routing = mock(LlmRoutingProperties.class);
        given(routing.endpoints()).willReturn(Map.of("local", mock(LlmRoutingProperties.Endpoint.class)));
        ObjectProvider<LlmRoutingProperties> provider = mock(ObjectProvider.class);
        given(provider.getIfAvailable()).willReturn(routing);
        mvc = MockMvcTester.of(new ChatFeedbackController(meters, provider));
    }

    @Test
    void compte_un_avis_par_modele_et_par_motif() {
        assertThat(post("""
                {"rating":"HELPFUL","endpoint":"local"}""")).hasStatus(204);
        assertThat(post("""
                {"rating":"UNHELPFUL","reason":"WRONG_FIGURES"}""")).hasStatus(204);

        assertThat(count("helpful", "none", "local")).isEqualTo(1);
        assertThat(count("unhelpful", "wrong_figures", "default")).isEqualTo(1);
    }

    @Test
    void un_modele_non_declare_ne_cree_pas_de_serie() {
        post("""
                {"rating":"HELPFUL","endpoint":"invente-1"}""");
        post("""
                {"rating":"HELPFUL","endpoint":"invente-2"}""");

        assertThat(count("helpful", "none", "unknown")).isEqualTo(2);
        assertThat(meters.getMeters()).hasSize(1);
    }

    @Test
    void refuse_un_avis_absent_inconnu_ou_contradictoire() {
        assertThat(post("{}")).hasStatus(400);
        assertThat(post("""
                {"rating":"PARFAIT"}""")).hasStatus(400);
        assertThat(post("""
                {"rating":"HELPFUL","reason":"TOO_LONG"}""")).hasStatus(400);
        assertThat(meters.getMeters()).isEmpty();
    }

    private org.springframework.test.web.servlet.assertj.MvcTestResult post(String body) {
        return mvc.post().uri("/api/agent/chat/feedback").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private double count(String rating, String reason, String endpoint) {
        return meters.get(ChatFeedbackController.METRIC).tags("rating", rating, "reason", reason, "endpoint", endpoint)
                .counter().count();
    }
}
