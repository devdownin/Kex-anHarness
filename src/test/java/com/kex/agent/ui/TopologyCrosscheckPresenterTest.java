// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.kafka.KafkaTopics;
import com.kex.agent.kafka.TopologyCrosscheckService;
import org.junit.jupiter.api.Test;

import static com.kex.agent.kafka.TopologyCrosscheckServiceTest.cluster;
import static com.kex.agent.kafka.TopologyCrosscheckServiceTest.fixture;
import static org.assertj.core.api.Assertions.assertThat;

class TopologyCrosscheckPresenterTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final A2uiProperties LIMITS = new A2uiProperties(true, 50, 5, Duration.ofMinutes(30));
    private final TopologyCrosscheckPresenter presenter = new TopologyCrosscheckPresenter();

    private static JsonNode result(KafkaTopics cluster) throws IOException {
        return JSON.valueToTree(TopologyCrosscheckService.compare(fixture("kafka_topology_sample_surfaces.json"), cluster));
    }

    private static JsonNode sample() throws IOException {
        return result(cluster(true, "orders.created", "payments.settled", "inventory.snapshots"));
    }

    private JsonNode model(JsonNode result) {
        return JSON.valueToTree(presenter.present(result, LIMITS).orElseThrow().dataModel());
    }

    @Test
    void la_regle_du_releve_partiel_est_toujours_dite_avec_ce_qui_rend_celui_ci_partiel() throws IOException {
        JsonNode model = model(sample());

        assertThat(model.get("partial").asText()).isEqualTo("Un relevé partiel ne prouve pas une absence. Ici : "
                + "4 référence(s) du code n'ont pas de nom de topic lisible.");
        assertThat(model.get("missingCaption").asText()).isEqualTo("Déclarés, non retrouvés dans le cluster");
        assertThat(model.get("unreferencedCaption").asText())
                .isEqualTo("Présents, non retrouvés dans le code lu (des références n'ont pas pu être résolues)");
        assertThat(model.get("present").get(0)).isEqualTo(JSON.readTree(
                "{\"topic\":\"orders.created\",\"sites\":\"src/main/java/shop/OrderListener.java:21 (écouteur)\"}"));
        assertThat(model.get("unresolved")).hasSize(4);
        assertThat(model.get("source").asText()).contains("commit 4f2a9c1");
    }

    @Test
    void un_cluster_partiel_ou_illisible_change_les_mots_et_ne_compte_pas_zero() throws IOException {
        JsonNode partial = model(result(cluster(false, "orders.created")));
        assertThat(partial.get("missingCaption").asText()).endsWith("dans le relevé partiel du cluster");
        assertThat(partial.get("partial").asText()).contains("la liste des topics du cluster est partielle");

        JsonNode unread = model(result(KafkaTopics.unavailable("serveur injoignable")));
        assertThat(unread.get("clusterCount")).isEqualTo(JSON.readTree(
                "{\"measured\":false,\"reason\":\"serveur injoignable\"}"));
        assertThat(unread.get("missingNote").asText()).startsWith("Cluster non lu");
    }

    @Test
    void une_erreur_ou_une_autre_forme_n_a_pas_de_vue_et_aucun_bouton_n_est_offert() throws IOException {
        assertThat(presenter.present(JSON.readTree("{\"error\":\"source_path est requis\"}"), LIMITS)).isEmpty();
        assertThat(presenter.present(null, LIMITS)).isEmpty();
        assertThat(presenter.actions(TopologyCrosscheckPresenter.TOOL, sample(), Map.of("source_path", "/target"))).isEmpty();
    }

    @Test
    void la_vue_respecte_le_protocole_et_les_catalogues() throws IOException {
        A2uiConformance.check(presenter.present(sample(), LIMITS).orElseThrow().components());
    }

    /** La vue que dessine {@code src/test/browser/a2ui.mjs}, figée ; {@code -Da2ui.regenerate=true} la réécrit. */
    @Test
    void la_vue_figee_pour_la_console_est_celle_que_le_presentateur_produit() throws IOException {
        var view = presenter.present(sample(), LIMITS).orElseThrow();
        JsonNode actual = JSON.valueToTree(Map.of("components", view.components(), "dataModel", view.dataModel()));
        java.nio.file.Path file = java.nio.file.Path.of("src/test/resources/a2ui/kafka_topology_crosscheck.view.json");
        if (Boolean.getBoolean("a2ui.regenerate")) {
            java.nio.file.Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
        }
        assertThat(JSON.readTree(java.nio.file.Files.readString(file))).isEqualTo(actual);
    }
}
