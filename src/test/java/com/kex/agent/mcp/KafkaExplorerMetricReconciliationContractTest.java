// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.kafka.MetricReconciliationContract;
import com.kex.agent.kafka.MetricReconciliationContract.Command;
import com.kex.agent.kafka.MetricReconciliationContract.Management;
import com.kex.agent.kafka.MetricReconciliationContract.Outcome;
import com.kex.agent.kafka.MetricReconciliationContract.Request;
import com.kex.agent.kafka.MetricReconciliationContract.Response;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Contrat vivant de la réconciliation des métriques d'ARGOS (A2.7) contre un Kafka SQL Explorer réel :
 * les champs que {@link MetricReconciliationContract} lit, sur un aller-retour qui crée, rejoue et
 * déprécie une métrique. Il a le droit de sauter, comme {@link KafkaExplorerImpactContractTest} :
 * l'image épinglée peut précéder le point d'entrée, ou l'avoir éteint ({@code 404}). Dès qu'elle le
 * sert, un champ renommé ou un rejeu qui ne rend plus {@code UNCHANGED} échoue ici.
 */
class KafkaExplorerMetricReconciliationContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Test
    void creer_rejouer_puis_deprecier_une_metrique_geree() throws Exception {
        String url = System.getenv("KAFKA_EXPLORER_MCP_URL");
        assumeTrue(url != null && !url.isBlank(), "Set KAFKA_EXPLORER_MCP_URL for the live contract");
        String token = System.getenv("KAFKA_EXPLORER_MCP_TOKEN");
        String topic = System.getenv().getOrDefault("KAFKA_EXPLORER_TEST_TOPIC", "demo.orders.1.received");
        String group = System.getenv().getOrDefault("KAFKA_EXPLORER_TEST_GROUP", "demo-orders");
        // Une clé par exécution : une Explorer réutilisée ne rejoue pas l'état d'une exécution précédente.
        String key = "contract-" + UUID.randomUUID();
        Command create = new Command(key, "ACTIVE", Map.of("name", "argos_contract_lag", "type", "GAUGE",
                "templateType", "CONSUMER_TIME_LAG", "templateParams", Map.of("topic", topic, "group", group)));

        HttpResponse<String> first = post(url, token, "c1-" + key, new Request("argos-contract", List.of(create)));
        assumeTrue(first.statusCode() != 404, "Cette image de l'Explorer ne sert pas la réconciliation des métriques");
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(first.headers().firstValue(MetricReconciliationContract.COMMAND_ID_HEADER)).hasValue("c1-" + key);
        Outcome created = single(first, "c1-" + key);
        assertThat(created.result()).as(created.error()).isEqualTo("CREATED");
        assertThat(created.externalKey()).isEqualTo(key);
        assertThat(created.metricId()).isNotBlank();
        assertThat(created.state()).isEqualTo("ACTIVE");

        // Le même identifiant de commande, rejoué : rien de créé, la même métrique.
        Outcome replayed = single(post(url, token, "c1-" + key, new Request("argos-contract", List.of(create))),
                "c1-" + key);
        assertThat(replayed.result()).isEqualTo("UNCHANGED");
        assertThat(replayed.metricId()).isEqualTo(created.metricId());

        Outcome deprecated = single(post(url, token, "c2-" + key, new Request("argos-contract",
                List.of(new Command(key, "DEPRECATED", null)))), "c2-" + key);
        assertThat(deprecated.result()).isEqualTo("STATE_CHANGED");
        assertThat(deprecated.state()).isEqualTo("DEPRECATED");

        Management management = management(url, created.metricId());
        assertThat(management.managedBy()).isEqualTo("argos-contract");
        assertThat(management.externalKey()).isEqualTo(key);
        assertThat(management.state()).isEqualTo("DEPRECATED");
        assertThat(management.lastCommandId()).isEqualTo("c2-" + key);
        assertThat(management.stateChangedAt()).isNotNull();
    }

    private static Outcome single(HttpResponse<String> response, String commandId) throws Exception {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        Response body = JSON.readValue(response.body(), Response.class);
        assertThat(body.commandId()).isEqualTo(commandId);
        assertThat(body.outcomes()).hasSize(1);
        Outcome outcome = body.outcomes().get(0);
        assertThat(outcome.result()).isIn(MetricReconciliationContract.RESULTS);
        assertThat(outcome.commandId()).isEqualTo(commandId);
        return outcome;
    }

    private static HttpResponse<String> post(String url, String token, String commandId, Request request)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url + MetricReconciliationContract.PATH))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header(MetricReconciliationContract.COMMAND_ID_HEADER, commandId)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(request)));
        if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Management management(String url, String metricId) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(url + "/api/metrics"))
                .timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        for (JsonNode metric : JSON.readTree(response.body())) {
            if (metricId.equals(metric.path("id").asText())) {
                return JSON.treeToValue(metric.path("management"), Management.class);
            }
        }
        throw new AssertionError("Métrique " + metricId + " absente de GET /api/metrics");
    }
}
