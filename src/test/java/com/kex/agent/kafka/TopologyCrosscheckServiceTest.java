// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.supervision.Coverage;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

public class TopologyCrosscheckServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    public static JsonNode fixture(String name) throws IOException {
        try (InputStream in = TopologyCrosscheckServiceTest.class.getResourceAsStream("/a2ui/" + name)) {
            return JSON.readTree(in);
        }
    }

    public static KafkaTopics cluster(boolean complete, String... names) {
        return new KafkaTopics(java.util.Arrays.stream(names).map(name -> new KafkaTopic(name, 3,
                MeasuredValue.from(null), MeasuredValue.from(null), false)).toList(),
                new Coverage(complete, complete ? com.kex.agent.supervision.StopReason.EXHAUSTED
                        : com.kex.agent.supervision.StopReason.TOPIC_LIMIT, List.of(), null),
                List.of(), false, null);
    }

    private static JsonNode crosscheck(String surfaces, KafkaTopics cluster) throws IOException {
        return JSON.valueToTree(TopologyCrosscheckService.compare(fixture(surfaces), cluster));
    }

    @Test
    void les_trois_colonnes_et_ce_qui_n_a_pas_pu_etre_resolu() throws IOException {
        JsonNode result = crosscheck("kafka_topology_sample_surfaces.json",
                cluster(true, "orders.created", "payments.settled", "inventory.snapshots", "__consumer_offsets"));

        assertThat(result.get("declared").findValuesAsText("topic"))
                .containsExactly("orders.created", "payments.settled", "payments.refunded");
        assertThat(result.get("declaredPresent")).isEqualTo(JSON.readTree("[\"orders.created\",\"payments.settled\"]"));
        assertThat(result.get("declaredNotFound")).isEqualTo(JSON.readTree("[\"payments.refunded\"]"));
        // Les topics internes de Kafka ne sont pas « non référencés ».
        assertThat(result.get("presentNotFoundInCode")).isEqualTo(JSON.readTree("[\"inventory.snapshots\"]"));
        assertThat(result.get("unresolved").findValuesAsText("reason")).containsExactly(
                "nom paramétré « ${shop.audit-topic} », non résolu",
                "motif de topics (topicPattern), non résolu",
                "topics donnés par une constante (Topics.STOCK), non résolue",
                "client Kafka sans nom de topic lisible");
        assertThat(result.get("conclusive")).isEqualTo(JSON.readTree("{\"absence\":true,\"unreferenced\":false}"));
        assertThat(result.get("declared").get(0).get("sites").get(0).get("path").asText())
                .isEqualTo("src/main/java/shop/OrderListener.java");
    }

    @Test
    void un_cluster_partiel_ou_illisible_ne_prouve_aucune_absence() throws IOException {
        JsonNode partial = crosscheck("kafka_topology_sample_surfaces.json", cluster(false, "orders.created"));
        assertThat(partial.get("conclusive").get("absence").asBoolean()).isFalse();
        assertThat(partial.get("cluster").get("complete").asBoolean()).isFalse();

        JsonNode unread = crosscheck("kafka_topology_sample_surfaces.json", KafkaTopics.unavailable("serveur injoignable"));
        assertThat(unread.get("declaredNotFound")).isEmpty();
        assertThat(unread.get("presentNotFoundInCode")).isEmpty();
        assertThat(unread.get("cluster").get("unavailable").asText()).isEqualTo("serveur injoignable");
    }

    @Test
    void sur_kafka_sql_explorer_myarchitec_ne_lit_aucun_nom_et_le_croisement_le_dit() throws IOException {
        // Résultat réel de extract_spec_surfaces sur Kafka SQL Explorer : onze clients, aucun écouteur.
        JsonNode result = crosscheck("myarchitec/extract_spec_surfaces.json", cluster(true, "demo.orders"));

        assertThat(result.get("declared")).isEmpty();
        assertThat(result.get("unresolved")).hasSize(11);
        assertThat(result.get("presentNotFoundInCode")).isEqualTo(JSON.readTree("[\"demo.orders\"]"));
        assertThat(result.get("conclusive").get("unreferenced").asBoolean()).isFalse();
    }

    @Test
    void une_annotation_coupee_par_myarchitec_est_signalee() throws IOException {
        String cut = "topics = {\"a\", \"" + "b".repeat(TopologyCrosscheckService.ANNOTATION_CUT) + "\"";
        JsonNode surfaces = JSON.readTree("{\"surfaces\":{\"messaging_and_events\":[{\"kind\":\"kafka_listener\","
                + "\"path\":\"L.java\",\"start_line\":1,\"details\":{\"annotation\":" + JSON.writeValueAsString(cut) + "}}]}}");

        JsonNode result = JSON.valueToTree(TopologyCrosscheckService.compare(surfaces, cluster(true, "a")));

        assertThat(result.get("declaredPresent")).isEqualTo(JSON.readTree("[\"a\"]"));
        assertThat(result.get("unresolved").get(0).get("reason").asText()).startsWith("annotation coupée");
    }

    @Test
    void le_service_appelle_myarchitec_puis_explorer_et_dit_un_echec_sans_lever() throws IOException {
        McpToolCatalog tools = mock(McpToolCatalog.class);
        KafkaViewService kafka = mock(KafkaViewService.class);
        TopologyCrosscheckService service = new TopologyCrosscheckService(tools, kafka,
                new TopologyCrosscheckProperties(true, "myarchitec", "extract_spec_surfaces"));
        given(tools.call(eq("myarchitec"), eq("extract_spec_surfaces"), any())).willReturn(new McpToolResult(
                "myarchitec", "extract_spec_surfaces", false, List.of(),
                JSON.convertValue(fixture("kafka_topology_sample_surfaces.json"), Map.class)));
        given(kafka.topics()).willReturn(cluster(true, "orders.created"));

        Map<String, Object> result = service.crosscheck("/target", "main");

        assertThat(result).containsKey("declaredPresent");
        verify(tools).call("myarchitec", "extract_spec_surfaces", Map.of("source_path", "/target", "ref", "main"));
        assertThat(service.enabled()).isTrue();

        assertThat(service.crosscheck(" ", null)).containsKey("error");
        given(tools.call(eq("myarchitec"), eq("extract_spec_surfaces"), any())).willReturn(new McpToolResult(
                "myarchitec", "extract_spec_surfaces", false, List.of("{\"error\":{\"code\":\"E\",\"message\":\"dépôt introuvable\"}}"), null));
        assertThat(service.crosscheck("/x", null).get("error").toString()).contains("dépôt introuvable");
        given(tools.call(eq("myarchitec"), eq("extract_spec_surfaces"), any())).willThrow(new IllegalStateException("hors ligne"));
        assertThat(service.crosscheck("/x", null).get("error").toString()).contains("hors ligne");
    }
}
