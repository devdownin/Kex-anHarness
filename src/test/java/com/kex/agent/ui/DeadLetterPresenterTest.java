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

class DeadLetterPresenterTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final A2uiProperties LIMITS = new A2uiProperties(true, 50, 5, Duration.ofMinutes(30));
    private final DeadLetterPresenter presenter = new DeadLetterPresenter();

    private static JsonNode fixture() throws IOException {
        try (InputStream in = DeadLetterPresenterTest.class.getResourceAsStream("/a2ui/kex_dlq_diagnosis.json")) {
            return JSON.readTree(in);
        }
    }

    private JsonNode model(JsonNode result, A2uiProperties limits) {
        return JSON.valueToTree(presenter.present(result, limits).orElseThrow().dataModel());
    }

    @Test
    void les_mesures_de_la_fenetre_sont_recopiees_avec_leur_statut() throws IOException {
        JsonNode model = model(fixture(), LIMITS);

        assertThat(model.get("arrivals")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":42}"));
        assertThat(model.get("share")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":2.5}"));
        assertThat(model.get("recentHalf").get("value").asInt()).isEqualTo(33);
        assertThat(model.get("trend").asText()).isEqualTo("INCREASING");
        assertThat(model.get("trendTone").asText()).isEqualTo("danger");
        assertThat(model.get("source").asText()).isEqualTo("Source : orders.payment");
    }

    @Test
    void sans_source_la_part_des_echecs_reste_non_mesuree_jamais_zero() throws IOException {
        ObjectNode result = (ObjectNode) fixture();
        ObjectNode data = (ObjectNode) result.get("data");
        data.remove("sourceTopic");
        data.set("sharePercent", JSON.readTree(
                "{\"value\":null,\"measured\":false,\"reason\":\"a complete aligned DLQ and source window is required\"}"));
        data.remove("sourceProduced");

        JsonNode model = model(result, LIMITS);
        assertThat(model.get("share").get("measured").asBoolean()).isFalse();
        assertThat(model.get("share").has("value")).isFalse();
        assertThat(model.get("share").get("reason").asText()).contains("aligned");
        assertThat(model.get("source").asText()).contains("pas mesurable");
    }

    @Test
    void la_tendance_est_celle_de_l_outil_meme_si_les_moities_disent_autre_chose() throws IOException {
        ObjectNode result = (ObjectNode) fixture();
        ((ObjectNode) result.get("data")).put("arrivalTrend", "UNKNOWN");

        JsonNode model = model(result, LIMITS);
        assertThat(model.get("trend").asText()).isEqualTo("UNKNOWN");
        assertThat(model.get("trendTone").asText()).isEqualTo("unknown");

        ((ObjectNode) result.get("data")).remove("arrivalTrend");
        assertThat(model(result, LIMITS).get("trend").asText()).isEqualTo("UNKNOWN");
    }

    @Test
    void les_tableaux_se_disent_de_l_echantillon_et_le_plafond_se_voit() throws IOException {
        JsonNode model = model(fixture(), LIMITS);

        assertThat(model.get("sample").asText())
                .startsWith("Échantillon : 20 messages récents, plafond de lecture atteint")
                .contains("ni toute la fenêtre ni une cause");
        assertThat(model.get("signatures").get(1).get("value").asText())
                .as("le marqueur anglais d'Explorer est traduit, rien d'autre").isEqualTo("Motif non lisible dans le message");
        assertThat(model.get("signatures").get(0).get("value").asText()).startsWith("PaymentGatewayTimeout");
        assertThat(model.get("partitions").get(1).get("occurrences").asInt()).isEqualTo(17);
        assertThat(model.get("caveats").asText()).startsWith("Réserves de l'outil : arrival counts");
    }

    @Test
    void un_echantillon_vide_le_dit_au_lieu_d_afficher_des_tableaux_muets() throws IOException {
        ObjectNode result = (ObjectNode) fixture();
        ObjectNode data = (ObjectNode) result.get("data");
        data.put("recordsSampled", 0).put("sampleTruncated", false);
        data.putArray("errorSignatures");
        data.putArray("repeatedKeys");
        data.putArray("sampledPartitions");

        JsonNode model = model(result, LIMITS);
        assertThat(model.get("sample").asText()).contains("l'échantillon est vide");
        assertThat(model.get("signaturesNote").asText()).isEqualTo("Aucun message dans l'échantillon.");
        assertThat(model.get("keysNote").asText()).isEqualTo("Aucune clé répétée dans l'échantillon.");
    }

    @Test
    void au_dela_du_plafond_la_vue_dit_combien_de_lignes_sont_masquees() throws IOException {
        JsonNode model = model(fixture(), new A2uiProperties(true, 2, 5, Duration.ofMinutes(30)));

        assertThat(model.get("signatures")).hasSize(2);
        assertThat(model.get("signaturesNote").asText()).isEqualTo("1 signature non affichée (plafond kex.ui.a2ui.max-rows)");
        assertThat(model.get("keysNote").asText()).isEmpty();
    }

    @Test
    void rafraichir_relance_le_meme_appel() throws IOException {
        var actions = presenter.actions(DeadLetterPresenter.TOOL, fixture(),
                Map.of("queueTopic", "orders.payment.dlq", "sourceTopic", "orders.payment"));

        assertThat(actions).singleElement().satisfies(action -> {
            assertThat(action.name()).isEqualTo(SurfaceAction.REFRESH);
            assertThat(action.arguments()).containsEntry("sourceTopic", "orders.payment");
        });
        assertThat(presenter.actions(DeadLetterPresenter.TOOL, fixture(), null)).isEmpty();
    }

    @Test
    void un_resultat_d_une_autre_forme_n_a_pas_de_vue() throws IOException {
        assertThat(presenter.present(JSON.readTree("{\"data\":{\"arrivals\":1}}"), LIMITS)).isEmpty();
        assertThat(presenter.present(JSON.readTree("{\"data\":[]}"), LIMITS)).isEmpty();
        assertThat(presenter.present(null, LIMITS)).isEmpty();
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
        java.nio.file.Path file = java.nio.file.Path.of("src/test/resources/a2ui/kex_dlq_diagnosis.view.json");
        if (Boolean.getBoolean("a2ui.regenerate")) {
            java.nio.file.Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
        }
        assertThat(JSON.readTree(java.nio.file.Files.readString(file))).isEqualTo(actual);
    }
}
