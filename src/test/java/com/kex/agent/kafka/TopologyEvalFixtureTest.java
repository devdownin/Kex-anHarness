// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.supervision.eval.AgentEvalMcpServer;
import com.kex.agent.supervision.eval.TopologyEvalCorpus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

/**
 * Les fixtures de l'évaluation du choix d'outil, passées au vrai croisement : si elles ne rendaient plus
 * les faits que les questions attendent, un modèle serait noté sur une réponse impossible.
 */
class TopologyEvalFixtureTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void les_fixtures_passees_au_vrai_croisement_rendent_les_faits_que_les_questions_attendent() throws IOException {
        TopologyEvalCorpus.Corpus corpus = TopologyEvalCorpus.load();
        McpToolCatalog tools = mock(McpToolCatalog.class);
        given(tools.call(anyString(), anyString(), any())).willAnswer(invocation -> {
            String connection = invocation.getArgument(0);
            String tool = invocation.getArgument(1);
            Map<String, Object> arguments = invocation.getArgument(2);
            TopologyEvalCorpus.Server server = connection.equals("myarchitec") ? corpus.myarchitec() : corpus.explorer();
            Map<String, Object> payload = AgentEvalMcpServer.byArgument(server.responses().get(tool), arguments);
            return new McpToolResult(connection, tool, payload == null, List.of(),
                    payload == null ? Map.of("error", Map.of("message", "fixture absente")) : payload);
        });
        KafkaViewService kafka = new KafkaViewService(tools,
                new KafkaProperties("kafka-explorer", "kex_list_topics", "kex_consumer_lag", 200));
        TopologyCrosscheckService service = new TopologyCrosscheckService(tools, kafka,
                new TopologyCrosscheckProperties(true, "myarchitec", "extract_spec_surfaces", "kafka_flow_graph", 20));

        JsonNode result = JSON.valueToTree(service.crosscheck("/srv/shop", null));

        // Ce que le croisement doit dire sur ce cluster : la pile de bout en bout l'a déjà vérifié.
        assertThat(result.at("/cluster/complete").asBoolean()).isTrue();
        assertThat(result.path("declaredNotFound")).isEmpty();
        assertThat(result.at("/flows/read").asBoolean()).isTrue();
        String text = result.toString();
        for (TopologyEvalCorpus.Scenario scenario : corpus.scenarios()) {
            if (!scenario.choose()) continue;
            for (List<String> alternatives : scenario.expect()) {
                assertThat(alternatives).as(scenario.id() + " : un fait que le croisement ne porte pas")
                        .anyMatch(text::contains);
            }
        }
        assertThat(result.at("/flows/undeclaredGroups/0/group").asText()).isEqualTo("legacy-reporting");
    }

}
