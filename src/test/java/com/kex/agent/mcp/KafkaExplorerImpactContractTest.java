// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Contrat vivant des cinq outils de lecture que l'Explorer a ajoutés pour l'impact métier, la santé du
 * cluster et les changements récents (docs/EXPLORER-OUTILS-PROPOSES.md). Séparé de
 * {@link KafkaExplorerLiveContractTest} parce qu'il a le droit de sauter : le job CI
 * {@code explorer-contract} exige que celui-là ait tourné en entier, et l'image qu'il épingle peut
 * précéder ces outils. Dès qu'elle les sert, la forme des champs que l'agent lit est vérifiée ici.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
class KafkaExplorerImpactContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> IMPACT_TOOLS = Set.of("kex_catch_up_estimate", "kex_pending_business_keys",
            "kex_consumer_progress", "kex_cluster_health", "kex_recent_changes");

    @Autowired McpToolCatalog catalog;

    /**
     * Les cinq outils de lecture ajoutés par l'Explorer pour l'impact métier, la santé du cluster et
     * les changements récents (docs/EXPLORER-OUTILS-PROPOSES.md). Une image qui ne les sert pas encore
     * saute le test plutôt que de l'échouer ; une image qui les sert doit garder la forme des champs
     * que l'agent lit — prompts, playbooks et la vérification par {@code kex_consumer_progress}.
     */
    @Test
    void kex_lit_la_forme_des_outils_d_impact_metier_quand_l_explorer_les_sert() throws Exception {
        String url = System.getenv("KAFKA_EXPLORER_MCP_URL");
        assumeTrue(url != null && !url.isBlank(), "Set KAFKA_EXPLORER_MCP_URL for the live contract");
        String topic = System.getenv().getOrDefault("KAFKA_EXPLORER_TEST_TOPIC", "demo.orders.1.received");
        String group = System.getenv().getOrDefault("KAFKA_EXPLORER_TEST_GROUP", "demo-orders");
        McpServerRegistration registration = new McpServerRegistration("explorer-contract", "HTTP", url,
                "/mcp", System.getenv("KAFKA_EXPLORER_MCP_TOKEN"), Map.of(), null, List.of(), Map.of(), true,
                Set.of(), Map.of());
        try {
            var server = catalog.register(registration);
            Set<String> served = server.tools().stream().map(McpToolInfo::name).collect(java.util.stream.Collectors.toSet());
            assumeTrue(served.containsAll(IMPACT_TOOLS), "Cette image de l'Explorer ne sert pas encore " + IMPACT_TOOLS);

            JsonNode estimate = call("kex_catch_up_estimate", Map.of("topic", topic, "groupId", group));
            assertThat(estimate.path("coverage").isObject()).isTrue();
            assertThat(estimate.path("data").path("verdict").asText())
                    .isIn("CATCHING_UP", "NOT_CATCHING_UP", "CAUGHT_UP", "NOT_ESTIMABLE");
            assertMeasured(estimate.path("data").path("backlogRecords"));
            assertMeasured(estimate.path("data").path("estimatedCatchUpAt"));

            JsonNode pending = call("kex_pending_business_keys", Map.of("topic", topic, "groupId", group));
            assertThat(pending.path("data").path("exhaustive").isBoolean()).isTrue();
            assertMeasured(pending.path("data").path("distinctKeys"));
            assertThat(pending.path("data").path("sampleKeys").isArray()).isTrue();

            // Le contrat de vérification de RESTART_CONSUMER : /data/advanced/{value,measured} et /coverage/windowEnd.
            JsonNode progress = call("kex_consumer_progress", Map.of("topic", topic, "groupId", group,
                    "since", java.time.Instant.now().toString()));
            JsonNode advanced = progress.path("data").path("advanced");
            assertMeasured(advanced);
            if (advanced.path("measured").booleanValue()) {
                assertThat(advanced.path("value").isBoolean()).isTrue();
                assertThat(progress.path("coverage").path("windowEnd").isTextual()).isTrue();
            }
            assertThat(progress.path("data").path("verdict").asText())
                    .isIn("PROGRESSING", "IDLE", "STALLED", "UNKNOWN");

            JsonNode health = call("kex_cluster_health", Map.of());
            assertThat(health.path("data").path("verdict").asText())
                    .isIn("HEALTHY", "DEGRADED", "UNAVAILABLE", "UNKNOWN");
            assertThat(health.path("data").path("offlinePartitions").path("topics").isArray()).isTrue();

            JsonNode changes = call("kex_recent_changes", Map.of("topics", List.of(topic),
                    "since", java.time.Instant.now().minusSeconds(3600).toString()));
            assertThat(changes.path("data").path("changes").isArray()).isTrue();
            assertThat(changes.path("data").path("observations").isArray()).isTrue();
        } finally {
            if (catalog.dynamicConnectionNames().contains("explorer-contract")) {
                catalog.unregister("explorer-contract");
            }
        }
    }

    /** Une valeur mesurée de l'Explorer : {@code measured} booléen, et un motif quand elle ne l'est pas. */
    private static void assertMeasured(JsonNode value) {
        assertThat(value.path("measured").isBoolean()).as(value.toString()).isTrue();
        if (!value.path("measured").booleanValue()) {
            assertThat(value.path("reason").asText()).as(value.toString()).isNotBlank();
        }
    }

    private JsonNode call(String tool, Map<String, Object> arguments) throws Exception {
        McpToolResult result = catalog.call("explorer-contract", tool, arguments);
        assertThat(result.error()).as(tool).isFalse();
        if (result.structuredContent() != null) {
            return JSON.valueToTree(result.structuredContent());
        }
        assertThat(result.content()).as(tool).isNotEmpty();
        return JSON.readTree(result.content().get(0));
    }
}
