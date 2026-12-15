// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kex.agent.kafka.FlowClusterCrosscheck;
import com.kex.agent.kafka.KafkaGroupLag;
import com.kex.agent.kafka.KafkaTopic;
import com.kex.agent.kafka.KafkaTopicLag;
import com.kex.agent.kafka.KafkaTopics;
import com.kex.agent.kafka.MeasuredValue;
import com.kex.agent.kafka.TopologyCrosscheckService;
import com.kex.agent.supervision.Coverage;
import com.kex.agent.supervision.StopReason;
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
        ObjectNode result = (ObjectNode) result(cluster(true, "orders.created", "payments.settled", "inventory.snapshots"));
        result.set("flows", flows(0));
        return result;
    }

    /** Le croisement par service du dépôt « shop » : un groupe actif, un groupe non vu, un groupe non déclaré. */
    private static JsonNode flows(int unnamedGroups) throws IOException {
        ObjectNode flow = (ObjectNode) fixture("myarchitec/kafka_flow_graph_shop.json").deepCopy();
        for (int i = 0; i < unnamedGroups; i++) flow.withArray("unresolved").addObject().put("role", "groupe");
        Coverage complete = new Coverage(true, StopReason.EXHAUSTED, List.of(), null);
        KafkaTopics cluster = new KafkaTopics(List.of(
                new KafkaTopic("orders.created", 3, new MeasuredValue(12, true, null), MeasuredValue.unmeasured("-"), false),
                new KafkaTopic("invoices.issued", 3, new MeasuredValue(0, true, null), MeasuredValue.unmeasured("-"), false)),
                complete, List.of(), false, null);
        Map<String, KafkaTopicLag> lags = Map.of(
                "orders.created", new KafkaTopicLag("orders.created", List.of(
                        new KafkaGroupLag("billing", "STABLE", "CONSUMER", MeasuredValue.unmeasured("-"),
                                MeasuredValue.unmeasured("-"), 0, "CAUGHT_UP", null, null),
                        new KafkaGroupLag("legacy-reporting", "STABLE", "CONSUMER", MeasuredValue.unmeasured("-"),
                                MeasuredValue.unmeasured("-"), 0, "CAUGHT_UP", null, null)),
                        2, 2, null, complete, List.of(), false, null),
                "invoices.issued", new KafkaTopicLag("invoices.issued", List.of(), 2, 2, null, complete, List.of(), false, null));
        return JSON.valueToTree(FlowClusterCrosscheck.compare(flow, cluster, lags::get, unnamedGroups > 0 ? 1 : 20));
    }

    @Test
    void les_flux_par_service_disent_groupe_non_vu_groupe_non_declare_et_topic_vide() throws IOException {
        JsonNode model = model(sample());

        assertThat(model.get("flows").findValuesAsText("finding")).contains(
                "groupe billing actif",
                "aucun groupe déclaré ne lit ce topic dans le cluster",
                "produit dans le code, vide dans le cluster (rétention comprise)");
        assertThat(model.get("flows").findValuesAsText("groups")).contains("billing", "notifier", "—");
        assertThat(model.get("undeclared").findValuesAsText("group")).containsExactly("legacy-reporting");
        // Le graphe du code « shop » a des appels sans nom : le titre le dit.
        assertThat(model.get("undeclaredCaption").asText()).endsWith("(relevé du code partiel)");

        ObjectNode capped = (ObjectNode) sample();
        capped.set("flows", flows(2));
        JsonNode cappedModel = model(capped);
        assertThat(cappedModel.get("flowsNote").asText()).contains("1 topic(s) au-delà de");
        assertThat(cappedModel.get("undeclaredNote").asText())
                .endsWith("2 identifiant(s) de groupe du code n'ont pas pu être lus : un groupe listé ici peut être l'un d'eux.");

        ObjectNode absent = (ObjectNode) sample();
        absent.set("flows", JSON.readTree("{\"read\":false,\"reason\":\"outil absent\"}"));
        JsonNode absentModel = model(absent);
        assertThat(absentModel.get("flowsNote").asText()).isEqualTo("Flux par service non croisés : outil absent.");
        assertThat(absentModel.get("flows")).isEmpty();
        absent.remove("flows");
        assertThat(model(absent).get("flowsNote").asText()).contains("croisement par service non rendu");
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
