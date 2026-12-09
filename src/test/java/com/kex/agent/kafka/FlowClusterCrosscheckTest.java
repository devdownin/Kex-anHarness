// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kex.agent.supervision.Coverage;
import com.kex.agent.supervision.StopReason;
import org.junit.jupiter.api.Test;

import static com.kex.agent.kafka.TopologyCrosscheckServiceTest.fixture;
import static org.assertj.core.api.Assertions.assertThat;

class FlowClusterCrosscheckTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Coverage COMPLETE = new Coverage(true, StopReason.EXHAUSTED, List.of(), null);
    private static final Coverage PARTIAL = new Coverage(false, StopReason.TOPIC_LIMIT, List.of(), null);

    private static KafkaTopic topic(String name, Object records) {
        MeasuredValue size = records == null ? MeasuredValue.unmeasured("topic illisible")
                : new MeasuredValue(records, true, null);
        return new KafkaTopic(name, 3, size, MeasuredValue.unmeasured("non demandé"), false);
    }

    private static KafkaGroupLag group(String id, String state) {
        return new KafkaGroupLag(id, state, "CONSUMER", MeasuredValue.unmeasured("-"), MeasuredValue.unmeasured("-"),
                0, "CAUGHT_UP", null, null);
    }

    private static KafkaTopicLag lag(String topic, int examined, int inCluster, KafkaGroupLag... groups) {
        return new KafkaTopicLag(topic, List.of(groups), examined, inCluster, null,
                examined >= inCluster ? COMPLETE : PARTIAL, List.of(), false, null);
    }

    private static KafkaTopics cluster(KafkaTopic... topics) {
        return new KafkaTopics(List.of(topics), COMPLETE, List.of(), false, null);
    }

    private static Map<String, JsonNode> byEdge(JsonNode result) {
        Map<String, JsonNode> rows = new java.util.LinkedHashMap<>();
        result.get("rows").forEach(row -> rows.put(row.get("service").asText() + ">" + row.get("role").asText()
                + ">" + row.get("topic").asText(), row));
        return rows;
    }

    private static JsonNode compare(JsonNode flow, KafkaTopics cluster, Function<String, KafkaTopicLag> lags, int max) {
        return JSON.valueToTree(FlowClusterCrosscheck.compare(flow, cluster, lags, max));
    }

    @Test
    void groupe_actif_groupe_non_vu_groupe_non_declare_et_topic_vide() throws IOException {
        JsonNode flow = fixture("myarchitec/kafka_flow_graph_shop.json");
        Map<String, KafkaTopicLag> lags = Map.of(
                "orders.created", lag("orders.created", 5, 5, group("billing", "Stable"), group("legacy-reporting", "STABLE"),
                        group("notifier", "EMPTY")),
                "invoices.issued", lag("invoices.issued", 5, 5));

        JsonNode result = compare(flow, cluster(topic("orders.created", 12), topic("invoices.issued", 0)), lags::get, 20);
        Map<String, JsonNode> rows = byEdge(result);

        assertThat(rows.get("billing>consomme>orders.created").get("verdict").asText()).isEqualTo("GROUP_ACTIVE");
        assertThat(rows.get("notifier>consomme>orders.created").get("verdict").asText()).isEqualTo("GROUP_IDLE");
        // Relevé des groupes complet : « non vu » est permis.
        assertThat(rows.get("notifier>consomme>invoices.issued").get("verdict").asText()).isEqualTo("GROUP_NOT_SEEN");
        assertThat(rows.get("billing>produit>invoices.issued").get("finding").asText())
                .isEqualTo("produit dans le code, vide dans le cluster (rétention comprise)");
        assertThat(rows.get("orders>produit>orders.created").get("verdict").asText()).isEqualTo("HAS_DATA");

        assertThat(result.get("undeclaredGroups").findValuesAsText("group")).containsExactly("legacy-reporting");
        // Le graphe du code est partiel (des appels sans nom) : un groupe vu n'est pas déclaré « orphelin ».
        assertThat(result.at("/conclusive/undeclared").asBoolean()).isFalse();
        assertThat(result.get("declaredGroups")).isEqualTo(JSON.readTree("[\"billing\",\"notifier\"]"));
    }

    @Test
    void un_releve_partiel_ne_prouve_pas_une_absence() throws IOException {
        JsonNode flow = fixture("myarchitec/kafka_flow_graph_shop.json");
        Map<String, KafkaTopicLag> lags = Map.of(
                "orders.created", lag("orders.created", 2, 5, group("other", "STABLE")),
                "invoices.issued", KafkaTopicLag.unavailable("invoices.issued", "Explorer hors ligne"));
        KafkaTopics partial = new KafkaTopics(List.of(topic("orders.created", null)), PARTIAL, List.of(), true, null);

        Map<String, JsonNode> rows = byEdge(compare(flow, partial, lags::get, 20));

        assertThat(rows.get("billing>consomme>orders.created").get("finding").asText())
                .isEqualTo("groupe déclaré non retrouvé dans un relevé partiel (2 groupe(s) examiné(s) sur 5)");
        assertThat(rows.get("orders>produit>orders.created").get("verdict").asText()).isEqualTo("SIZE_UNMEASURED");
        assertThat(rows.get("billing>produit>invoices.issued").get("verdict").asText()).isEqualTo("TOPIC_NOT_FOUND_PARTIAL");

        KafkaTopics unread = KafkaTopics.unavailable("Explorer hors ligne");
        assertThat(byEdge(compare(flow, unread, lags::get, 20)).get("orders>produit>orders.created").get("verdict").asText())
                .isEqualTo("CLUSTER_NOT_READ");
    }

    @Test
    void groupe_non_lu_plafond_et_lag_illisible() throws IOException {
        ObjectNode flow = (ObjectNode) fixture("myarchitec/kafka_flow_graph_shop.json").deepCopy();
        flow.withArray("edges").forEach(edge -> {
            if (edge.path("kind").asText().equals("consumes")) ((ObjectNode) edge).putArray("groups");
        });
        flow.withArray("unresolved").addObject().put("role", "groupe").put("reason", "identifiant calculé");
        Map<String, KafkaTopicLag> lags = Map.of(
                "orders.created", lag("orders.created", 1, 1, group("x", "STABLE")),
                "invoices.issued", KafkaTopicLag.unavailable("invoices.issued", "Explorer hors ligne"));
        KafkaTopics cluster = cluster(topic("orders.created", 1), topic("invoices.issued", 1));

        JsonNode result = compare(flow, cluster, lags::get, 20);
        Map<String, JsonNode> rows = byEdge(result);
        assertThat(rows.get("billing>consomme>orders.created").get("finding").asText())
                .isEqualTo("groupe non lu dans le code : comparaison impossible (groupes vus : x)");
        assertThat(rows.get("notifier>consomme>invoices.issued").get("finding").asText())
                .isEqualTo("groupes du topic non relevés : Explorer hors ligne");
        assertThat(result.get("unnamedGroups").asInt()).isEqualTo(1);

        JsonNode capped = compare(flow, cluster, lags::get, 1);
        assertThat(capped.get("lagTopicsNotRead")).isEqualTo(JSON.readTree("[\"invoices.issued\"]"));
        assertThat(byEdge(capped).get("notifier>consomme>invoices.issued").get("verdict").asText()).isEqualTo("GROUPS_NOT_READ");
        assertThat(capped.at("/conclusive/groupsRead").asBoolean()).isFalse();
    }

    private static void identity(JsonNode flow, String service, String json) throws IOException {
        for (JsonNode node : flow.get("services")) {
            if (node.get("name").asText().equals(service)) ((ObjectNode) node).set("identity", JSON.readTree(json));
        }
    }

    @Test
    void les_lignes_portent_le_composant_declare_et_deux_modules_n_en_font_qu_un() throws IOException {
        JsonNode flow = fixture("myarchitec/kafka_flow_graph_shop.json").deepCopy();
        identity(flow, "billing", """
                {"status":"declared","component_id":"billing-service","system":"shop","owner":"group:billing",
                 "previous_ids":["billing"],"source_file":"billing/catalog-info.yaml"}""");
        identity(flow, "notifier", """
                {"status":"declared","component_id":"billing-service","system":"shop","owner":"group:billing",
                 "previous_ids":["billing"],"source_file":"catalog-info.yaml"}""");
        identity(flow, "orders", """
                {"status":"absent","note":"aucun catalog-info.yaml"}""");

        JsonNode result = compare(flow, cluster(topic("orders.created", 12), topic("invoices.issued", 3)),
                topic -> lag(topic, 1, 1), 20);
        Map<String, JsonNode> rows = byEdge(result);

        assertThat(rows.get("billing>consomme>orders.created").get("componentId").asText()).isEqualTo("billing-service");
        assertThat(rows.get("notifier>consomme>invoices.issued").get("componentId").asText()).isEqualTo("billing-service");
        // Le nom du répertoire ne tient jamais lieu d'identité.
        assertThat(rows.get("orders>produit>orders.created").get("componentId").isNull()).isTrue();
        assertThat(rows.get("orders>produit>orders.created").get("identity").asText()).isEqualTo("absent");

        assertThat(result.get("components")).hasSize(1);
        JsonNode component = result.get("components").get(0);
        assertThat(component.get("componentId").asText()).isEqualTo("billing-service");
        assertThat(component.get("services")).isEqualTo(JSON.readTree("[\"billing\",\"notifier\"]"));
        assertThat(component.get("previousIds")).isEqualTo(JSON.readTree("[\"billing\"]"));
        assertThat(result.get("unidentifiedServices").findValuesAsText("service")).containsExactly("orders");
        assertThat(result.at("/conclusive/identified").asBoolean()).isFalse();
    }

    @Test
    void une_identite_ambigue_ou_non_rendue_ne_donne_aucun_composant() throws IOException {
        JsonNode flow = fixture("myarchitec/kafka_flow_graph_shop.json").deepCopy();
        identity(flow, "billing", """
                {"status":"ambiguous","candidates":["a","b"],"component_id":"a"}""");

        JsonNode result = compare(flow, cluster(topic("orders.created", 12), topic("invoices.issued", 3)),
                topic -> lag(topic, 1, 1), 20);

        assertThat(result.get("components")).isEmpty();
        assertThat(byEdge(result).get("billing>consomme>orders.created").get("identity").asText()).isEqualTo("ambiguous");
        // Un MyArchitec antérieur au catalogue ne rend pas d'identité : dit tel quel, pas « absent ».
        assertThat(byEdge(result).get("orders>produit>orders.created").get("identity").asText()).isEqualTo("not_read");
    }
}
