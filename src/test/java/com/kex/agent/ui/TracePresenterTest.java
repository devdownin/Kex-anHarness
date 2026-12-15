// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TracePresenterTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final A2uiProperties LIMITS = new A2uiProperties(true, 50, 5, Duration.ofMinutes(30));
    private final TracePresenter presenter = new TracePresenter();

    private static JsonNode fixture() throws IOException {
        try (InputStream in = TracePresenterTest.class.getResourceAsStream("/a2ui/kex_trace_key.json")) {
            return JSON.readTree(in);
        }
    }

    private JsonNode model(JsonNode result, A2uiProperties limits) {
        return JSON.valueToTree(presenter.present(result, limits).orElseThrow().dataModel());
    }

    @Test
    void une_latence_absente_n_est_jamais_zero_et_dit_pourquoi() throws IOException {
        JsonNode hops = model(fixture(), LIMITS).get("hops");

        // Premier saut : pas de saut précédent, donc pas de latence du tout — ni 0, ni « non mesurée ».
        assertThat(hops.get(0).get("latency").isNull()).isTrue();
        assertThat(hops.get(1).get("latency")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":4200}"));
        assertThat(hops.get(2).get("latency").get("measured").asBoolean()).isFalse();
        assertThat(hops.get(2).get("latency").has("value")).isFalse();
        assertThat(hops.get(2).get("latency").get("reason").asText()).contains("horloges");
    }

    @Test
    void un_champ_de_latence_manquant_reste_absent_du_resultat() throws IOException {
        JsonNode result = JSON.readTree("{\"data\":{\"hops\":[{\"topic\":\"a\"},{\"topic\":\"b\"}]}}");

        assertThat(model(result, LIMITS).get("hops").get(1).get("latency").get("reason").asText())
                .isEqualTo("absent du résultat de l'outil");
    }

    @Test
    void le_saut_le_plus_lent_et_le_plafond_d_occurrences_sont_ceux_de_l_outil() throws IOException {
        JsonNode model = model(fixture(), LIMITS);

        assertThat(model.get("summary").asText()).isEqualTo("3 sauts · le plus lent : payments.authorized");
        assertThat(model.get("hops").get(1).get("slowest").asBoolean()).isTrue();
        assertThat(model.get("hops").get(2).get("occurrencesCapped").asBoolean()).isTrue();
        assertThat(model.get("hops").get(2).get("occurrences").asInt()).isEqualTo(50);
        assertThat(model.get("clockSkew").asText()).startsWith("Horloges en désaccord : orders.shipped");
        assertThat(model.get("coverage").has("resumeToken")).as("le jeton ne va pas au navigateur").isFalse();
    }

    @Test
    void une_trace_vide_sur_un_releve_partiel_n_est_pas_une_absence() throws IOException {
        ObjectNode partial = (ObjectNode) fixture();
        ((ObjectNode) partial.get("data")).putArray("hops");
        assertThat(model(partial, LIMITS).get("empty").asText()).contains("pas une absence");
        assertThat(model(partial, LIMITS).get("summary").asText()).isEqualTo("Aucun saut trouvé.");

        ObjectNode complete = partial.deepCopy();
        ((ObjectNode) complete.get("coverage")).put("stopReason", "EXHAUSTED").putArray("topicsNotReached");
        assertThat(model(complete, LIMITS).get("empty").asText()).isEqualTo("Clé introuvable dans tout ce que l'outil a lu.");
    }

    @Test
    void au_dela_du_plafond_la_vue_dit_combien_de_sauts_sont_masques() throws IOException {
        JsonNode model = model(fixture(), new A2uiProperties(true, 2, 5, Duration.ofMinutes(30)));

        assertThat(model.get("hops")).hasSize(2);
        assertThat(model.get("hopsNote").asText()).isEqualTo("1 saut non affiché (plafond kex.ui.a2ui.max-rows)");
        assertThat(model.get("summary").asText()).startsWith("3 sauts");
    }

    @Test
    void relancer_et_poursuivre_viennent_de_l_appel_et_du_resultat_jamais_du_modele() throws IOException {
        var actions = presenter.actions("kex_trace_key", fixture(), Map.of("value", "ORD-1042", "mode", "EXACT_KEY"));

        assertThat(actions).extracting(SurfaceAction::name).containsExactly(SurfaceAction.REFRESH, SurfaceAction.RESUME);
        assertThat(actions.get(0).arguments()).containsEntry("value", "ORD-1042");
        assertThat(actions.get(1).tool()).isEqualTo("kex_resume_trace");
        assertThat(actions.get(1).arguments()).isEqualTo(Map.of("resumeToken", "rt-7f3a9c"));

        // Le jeton d'une reprise ne sert qu'une fois : la reprise ne se relance pas, elle se poursuit.
        assertThat(presenter.actions("kex_resume_trace", fixture(), Map.of("resumeToken", "rt-old")))
                .extracting(SurfaceAction::name).containsExactly(SurfaceAction.RESUME);

        ObjectNode done = (ObjectNode) fixture();
        ((ObjectNode) done.get("coverage")).remove("resumeToken");
        assertThat(presenter.actions("kex_trace_key", done, null)).isEmpty();
    }

    @Test
    void un_resultat_d_une_autre_forme_n_a_pas_de_vue() throws IOException {
        assertThat(presenter.present(JSON.readTree("{\"data\":{\"criterion\":\"x\"}}"), LIMITS)).isEmpty();
        assertThat(presenter.present(JSON.readTree("{\"hops\":[]}"), LIMITS)).isEmpty();
        assertThat(presenter.present(null, LIMITS)).isEmpty();
        assertThat(presenter.tools()).containsExactlyInAnyOrder("kex_trace_key", "kex_resume_trace");
    }

    @Test
    void la_vue_respecte_le_protocole_et_les_catalogues() throws IOException {
        A2uiConformance.check(presenter.present(fixture(), LIMITS).orElseThrow().components());
    }

    /** La vue que dessine {@code src/test/browser/a2ui.mjs}, figée ; {@code -Da2ui.regenerate=true} la réécrit. */
    @Test
    void la_vue_figee_pour_la_console_est_celle_que_le_presentateur_produit() throws IOException {
        var view = presenter.present(fixture(), LIMITS).orElseThrow();
        JsonNode actual = JSON.valueToTree(Map.of("components", view.components(), "dataModel", view.dataModel()));
        java.nio.file.Path file = java.nio.file.Path.of("src/test/resources/a2ui/kex_trace_key.view.json");
        if (Boolean.getBoolean("a2ui.regenerate")) {
            java.nio.file.Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
        }
        assertThat(JSON.readTree(java.nio.file.Files.readString(file))).isEqualTo(actual);
    }
}
