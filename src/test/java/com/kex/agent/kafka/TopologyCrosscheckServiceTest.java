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
    void sur_kafka_sql_explorer_les_producteurs_et_la_configuration_donnent_les_noms() throws IOException {
        // Résultat réel de extract_spec_surfaces sur Kafka SQL Explorer : aucun écouteur, des envois par
        // accesseur de configuration, que MyArchitec relie à application.yml ou au défaut de la classe.
        JsonNode result = crosscheck("myarchitec/extract_spec_surfaces.json",
                cluster(true, "demo.orders", "internal.audit.history", "internal.field.mappings"));

        assertThat(result.get("declared").findValuesAsText("topic")).containsExactlyInAnyOrder(
                "internal.audit.history", "internal.field.mappings", "internal.metrics.config", "internal.mcp.audit");
        assertThat(result.get("declaredPresent")).isEqualTo(
                JSON.readTree("[\"internal.audit.history\",\"internal.field.mappings\"]"));
        assertThat(result.get("declaredNotFound")).isEqualTo(
                JSON.readTree("[\"internal.metrics.config\",\"internal.mcp.audit\"]"));
        assertThat(result.get("presentNotFoundInCode")).isEqualTo(JSON.readTree("[\"demo.orders\"]"));
        // Explorer lit les topics que l'utilisateur choisit : douze lectures et un envoi par paramètre,
        // plus le pool de consommateurs, seul client dont aucun appel n'est relevé dans son fichier.
        assertThat(result.get("unresolved")).hasSize(14);
        assertThat(result.get("unresolved").findValuesAsText("reason"))
                .contains("envoi vers « topicName », non résolu", "lecture de « session.topics », non résolue")
                .containsOnlyOnce("client Kafka sans nom de topic lisible");
        assertThat(result.get("conclusive").get("unreferenced").asBoolean()).isFalse();
        JsonNode history = sites(result, "internal.audit.history");
        assertThat(history.findValuesAsText("role")).contains("producteur", "consommateur", "configuration");
        // Le défaut de ExplorerConfig est redéfini par application.yml : seul le fichier compte.
        assertThat(history.findValuesAsText("path")).noneMatch(path -> path.endsWith("ExplorerConfig.java"));
        assertThat(history.findValuesAsText("resolvedVia")).allMatch(via -> via.contains("application.yml"));
    }

    @Test
    void un_envoi_ambigu_ou_un_defaut_d_environnement_est_dit() throws IOException {
        JsonNode surfaces = JSON.readTree("""
                {"surfaces":{"messaging_and_events":[
                  {"kind":"kafka_producer","path":"P.java","start_line":3,"symbol":"P",
                   "details":{"call":"KafkaTemplate.send","topic_expression":"p.getRetryTopic()",
                              "property_hint":"retry-topic","candidates":["r.one","r.two"]}},
                  {"kind":"kafka_producer","path":"P.java","start_line":4,"symbol":"P",
                   "details":{"call":"KafkaTemplate.send","topic":"orders.created"}},
                  {"kind":"kafka_client","path":"P.java","start_line":1,"symbol":"P","details":{}},
                  {"kind":"kafka_client","path":"Pool.java","start_line":1,"symbol":"Pool","details":{}},
                  {"kind":"kafka_consumer","path":"P.java","start_line":5,"symbol":"P",
                   "details":{"call":"consumer.subscribe","topic_pattern":"orders\\\\..*"}},
                  {"kind":"kafka_consumer","path":"P.java","start_line":6,"symbol":"P",
                   "details":{"call":"consumer.assign","topic":"orders.created","variable":"topic"}},
                  {"kind":"kafka_topic_config","path":"application.yml","start_line":7,"symbol":"app.refund-topic",
                   "details":{"property":"app.refund-topic","topic":"orders.refund",
                              "placeholder":"${REFUND:orders.refund}","default_only":true}},
                  {"kind":"kafka_topic_config","path":"application.yml","start_line":8,"symbol":"app.secret-topic",
                   "details":{"property":"app.secret-topic","topic_expression":"${SECRET:}"}},
                  {"kind":"kafka_topic_config","path":"Props.java","start_line":9,"symbol":"app.refund-topic",
                   "details":{"property":"app.refundTopic","topic":"orders.refund.old","source":"java_default"}}
                ]}}""");

        JsonNode result = JSON.valueToTree(TopologyCrosscheckService.compare(surfaces, cluster(true, "orders.created")));

        assertThat(result.get("declared").findValuesAsText("topic")).containsExactly("orders.created", "orders.refund");
        assertThat(result.get("unresolved").findValuesAsText("reason")).containsExactly(
                "envoi vers « p.getRetryTopic() », non résolu (plusieurs valeurs possibles : r.one, r.two)",
                "client Kafka sans nom de topic lisible",
                "motif de topics « orders\\..* », non résolu",
                "propriété app.secret-topic = « ${SECRET:} », non résolue");
        // Le client de P.java est couvert par ses appels relevés ; celui de Pool.java ne l'est pas.
        assertThat(result.get("unresolved").get(1).get("path").asText()).isEqualTo("Pool.java");
        assertThat(sites(result, "orders.created").findValuesAsText("role")).containsExactly("producteur", "consommateur");
        assertThat(sites(result, "orders.refund").get(0).get("note").asText())
                .isEqualTo("défaut de ${REFUND:orders.refund}, l'environnement peut le remplacer");
        assertThat(result.get("declaredNotFound")).isEqualTo(JSON.readTree("[\"orders.refund\"]"));
    }

    private static JsonNode sites(JsonNode result, String topic) {
        for (JsonNode entry : result.get("declared")) {
            if (entry.get("topic").asText().equals(topic)) return entry.get("sites");
        }
        throw new AssertionError("topic non déclaré : " + topic);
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
                new TopologyCrosscheckProperties(true, "myarchitec", "extract_spec_surfaces", "kafka_flow_graph", 20));
        given(tools.call(eq("myarchitec"), eq("extract_spec_surfaces"), any())).willReturn(new McpToolResult(
                "myarchitec", "extract_spec_surfaces", false, List.of(),
                JSON.convertValue(fixture("kafka_topology_sample_surfaces.json"), Map.class)));
        given(tools.call(eq("myarchitec"), eq("kafka_flow_graph"), any())).willReturn(new McpToolResult(
                "myarchitec", "kafka_flow_graph", false, List.of(),
                JSON.convertValue(fixture("myarchitec/kafka_flow_graph_shop.json"), Map.class)));
        given(kafka.topics(true)).willReturn(cluster(true, "orders.created"));
        given(kafka.lag("orders.created")).willReturn(KafkaTopicLag.unavailable("orders.created", "hors ligne"));

        Map<String, Object> result = service.crosscheck("/target", "main");

        assertThat(result).containsKey("declaredPresent");
        assertThat(JSON.valueToTree(result).at("/flows/read").asBoolean()).isTrue();
        verify(kafka).lag("orders.created");

        // Le croisement par service échoue seul : celui par topic reste.
        given(tools.call(eq("myarchitec"), eq("kafka_flow_graph"), any())).willThrow(new IllegalStateException("outil absent"));
        Map<String, Object> degraded = service.crosscheck("/target", "main");
        assertThat(degraded).containsKey("declaredPresent");
        assertThat(JSON.valueToTree(degraded).at("/flows/reason").asText()).contains("outil absent");
        org.mockito.Mockito.doReturn(new McpToolResult("myarchitec", "kafka_flow_graph", false,
                List.of("{\"error\":{\"message\":\"inconnu\"}}"), null))
                .when(tools).call(eq("myarchitec"), eq("kafka_flow_graph"), any());
        assertThat(JSON.valueToTree(service.crosscheck("/target", "main")).at("/flows/reason").asText()).endsWith(": inconnu");
        TopologyCrosscheckService withoutFlows = new TopologyCrosscheckService(tools, kafka,
                new TopologyCrosscheckProperties(true, "myarchitec", "extract_spec_surfaces", "", 20));
        assertThat(JSON.valueToTree(withoutFlows.crosscheck("/target", null)).at("/flows/read").asBoolean()).isFalse();
        verify(tools, org.mockito.Mockito.atLeastOnce())
                .call("myarchitec", "extract_spec_surfaces", Map.of("source_path", "/target", "ref", "main"));
        assertThat(service.enabled()).isTrue();

        assertThat(service.crosscheck(" ", null)).containsKey("error");
        given(tools.call(eq("myarchitec"), eq("extract_spec_surfaces"), any())).willReturn(new McpToolResult(
                "myarchitec", "extract_spec_surfaces", false, List.of("{\"error\":{\"code\":\"E\",\"message\":\"dépôt introuvable\"}}"), null));
        assertThat(service.crosscheck("/x", null).get("error").toString()).contains("dépôt introuvable");
        given(tools.call(eq("myarchitec"), eq("extract_spec_surfaces"), any())).willThrow(new IllegalStateException("hors ligne"));
        assertThat(service.crosscheck("/x", null).get("error").toString()).contains("hors ligne");
    }

    @Test
    void le_croisement_verse_a_l_audit_part_tel_quel_et_un_echec_est_dit() {
        McpToolCatalog tools = mock(McpToolCatalog.class);
        TopologyCrosscheckService service = new TopologyCrosscheckService(tools, mock(KafkaViewService.class),
                new TopologyCrosscheckProperties(true, "myarchitec", "extract_spec_surfaces", "kafka_flow_graph", 20));
        Map<String, Object> crosscheck = Map.of("declared", List.of(Map.of("topic", "orders.created")));
        given(tools.call(eq("myarchitec"), eq("import_kafka_crosscheck"), any())).willReturn(new McpToolResult(
                "myarchitec", "import_kafka_crosscheck", false, List.of(), Map.of(
                        "findings", List.of("[Croisement cluster] Topic produit dans le code, vide dans le cluster : invoices.issued"),
                        "skipped", List.of(Map.of("verdict", "SIZE_UNMEASURED")),
                        "review_sheet", Map.of("review_sheet_path", "/audit/human-review.yml"))));

        Map<String, Object> audit = service.importIntoAudit(crosscheck, "/target", "/audit");

        assertThat(audit).containsEntry("imported", true).containsEntry("skipped", 1)
                .containsEntry("reviewSheet", "/audit/human-review.yml");
        // Le croisement calculé part tel quel : le modèle n'a fourni que le dossier.
        verify(tools).call("myarchitec", "import_kafka_crosscheck", Map.of("crosscheck", crosscheck,
                "output_dir", "/audit", "source_path", "/target", "export_sheet", true));

        // Un croisement échoué ne part pas ; un refus de MyArchitec ou de la politique d'outils est dit.
        assertThat(service.importIntoAudit(Map.of("error", "x"), "/target", "/audit")).containsEntry("imported", false);
        given(tools.call(eq("myarchitec"), eq("import_kafka_crosscheck"), any())).willReturn(new McpToolResult(
                "myarchitec", "import_kafka_crosscheck", false,
                List.of("{\"error\":{\"code\":\"REPO_INACCESSIBLE\",\"message\":\"lancer bootstrap_audit d'abord\"}}"), null));
        assertThat(service.importIntoAudit(crosscheck, null, "/audit").get("reason").toString())
                .endsWith(": lancer bootstrap_audit d'abord");
        given(tools.call(eq("myarchitec"), eq("import_kafka_crosscheck"), any()))
                .willThrow(new com.kex.agent.mcp.McpToolForbiddenException("myarchitec", "import_kafka_crosscheck"));
        assertThat(service.importIntoAudit(crosscheck, null, "/audit").get("reason").toString())
                .startsWith("Argos Architect n'a pas importé le croisement : ");
    }
}
