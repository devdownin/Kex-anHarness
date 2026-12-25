// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.io.IOException;
import java.time.Duration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PrometheusClientTest {

    private FakePrometheus prometheus;
    private PrometheusClient client;

    @BeforeEach
    void setUp() throws IOException {
        prometheus = new FakePrometheus().start();
        client = new PrometheusClient(prometheus.url() + "/", "s3cret", Duration.ofSeconds(2), new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        prometheus.stop();
    }

    @Test
    void la_requete_part_encodee_avec_son_jeton() {
        prometheus.value = query -> "0.25";

        assertThat(client.query("up{job=\"a&b\"} + 1")).hasValue(0.25);
        assertThat(prometheus.queries).containsExactly("up{job=\"a&b\"} + 1");
        assertThat(prometheus.authorizations).containsExactly("Bearer s3cret");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "+Inf", "-Inf"})
    void une_valeur_qui_n_est_pas_un_nombre_n_est_pas_une_mesure(String value) {
        prometheus.value = query -> value;

        assertThat(client.query("up")).isEmpty();
    }

    @Test
    void aucune_serie_n_est_pas_zero() {
        assertThat(client.query("up")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"status\":\"error\",\"error\":\"x\"}", "pas du json",
            "{\"status\":\"success\",\"data\":{\"result\":[{\"value\":[1,\"1\"]},{\"value\":[1,\"2\"]}]}}",
            "{\"status\":\"success\",\"data\":{\"result\":[{\"value\":[1,\"abc\"]}]}}"})
    void une_reponse_inexploitable_est_une_panne_pas_une_absence(String body) {
        prometheus.body = body;

        assertThatThrownBy(() -> client.query("up")).isInstanceOf(PrometheusClient.Unavailable.class);
    }

    @Test
    void une_erreur_http_ou_un_serveur_eteint_est_une_panne() {
        prometheus.status = 503;
        assertThatThrownBy(() -> client.query("up")).isInstanceOf(PrometheusClient.Unavailable.class).hasMessageContaining("503");
        prometheus.stop();
        assertThatThrownBy(() -> client.query("up")).isInstanceOf(PrometheusClient.Unavailable.class).hasMessageContaining("injoignable");
    }
}
