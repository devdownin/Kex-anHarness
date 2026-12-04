// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.memory.FileLearningRepository;
import com.kex.agent.skills.McpSkillImporter;
import com.kex.agent.skills.SkillsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Opt-in contract against a running Kafka SQL Explorer /mcp and a seeded demo topic.
 * Run with KAFKA_EXPLORER_MCP_URL=http://localhost:8080 and
 * ./mvnw -Dtest=KafkaExplorerLiveContractTest test. A missing URL skips the test.
 *
 * <p>The process stage deliberately names no consumer group: the group is optional in the
 * contract, and Explorer 2.3.0 refused such a stage before the tool ran — its schema marked
 * every stage component required. The CI job {@code explorer-contract} runs this against the
 * image docker-compose.yml pins, so a regression of that kind fails a pull request here.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("mcp-it")
class KafkaExplorerLiveContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> TOOLS = Set.of("kex_process_health", "kex_topic_activity",
            "kex_diagnose_consumer", "kex_flow_health", "kex_compare_process_state",
            "kex_incident_evidence", "kex_dlq_diagnosis", "kex_compare_windows");
    private static final Set<String> IMPACT_TOOLS = Set.of("kex_catch_up_estimate", "kex_pending_business_keys",
            "kex_consumer_progress", "kex_cluster_health", "kex_recent_changes");

    @Autowired McpToolCatalog catalog;

    @Test
    void kex_consumes_the_eight_real_kafka_explorer_tools() throws Exception {
        String url = System.getenv("KAFKA_EXPLORER_MCP_URL");
        assumeTrue(url != null && !url.isBlank(), "Set KAFKA_EXPLORER_MCP_URL for the live contract");
        String topic = System.getenv().getOrDefault("KAFKA_EXPLORER_TEST_TOPIC", "demo.orders.1.received");
        String group = System.getenv().getOrDefault("KAFKA_EXPLORER_TEST_GROUP", "demo-orders");
        String token = System.getenv("KAFKA_EXPLORER_MCP_TOKEN");
        McpServerRegistration registration = new McpServerRegistration("explorer-contract", "HTTP", url,
                "/mcp", token, Map.of(), null, List.of(), Map.of(), true, TOOLS, Map.of());
        try {
            var server = catalog.register(registration);
            assertThat(server.tools()).extracting(McpToolInfo::name).containsAll(TOOLS);
            var stages = List.of(Map.of("name", "input", "topic", topic));
            Map<String, Object> process = Map.of("process", "contract-demo", "stages", stages);
            JsonNode health = call("kex_process_health", process);
            String measurementId = health.path("data").path("measurementId").asText();
            assertThat(measurementId).isNotBlank();
            assertThat(health.path("coverage").isObject()).isTrue();
            assertThat(health.path("data").path("offsetsProduced").path("measured").isBoolean()).isTrue();
            for (var request : Map.<String, Map<String, Object>>of(
                    "kex_topic_activity", Map.of("topics", List.of(topic)),
                    "kex_diagnose_consumer", Map.of("topic", topic, "groupId", group),
                    "kex_flow_health", Map.of("topics", List.of(topic)),
                    "kex_incident_evidence", process).entrySet()) {
                JsonNode result = call(request.getKey(), request.getValue());
                assertThat(result.path("coverage").isObject()).as(request.getKey()).isTrue();
            }
            JsonNode comparison = call("kex_compare_process_state", Map.of(
                    "process", "contract-demo", "stages", stages, "beforeMeasurementId", measurementId));
            assertThat(comparison.path("data").path("beforeMeasurementId").asText())
                    .isEqualTo(measurementId);
            assertThat(comparison.path("data").path("afterMeasurementId").asText()).isNotBlank();
            assertThat(comparison.path("data").path("verdict").asText()).isNotBlank();
            JsonNode windows = call("kex_compare_windows", Map.of("topics", List.of(topic)));
            assertThat(windows.path("coverage").isObject()).isTrue();
            assertThat(windows.path("data").path("topics").isArray()).isTrue();
            String dlq = System.getenv("KAFKA_EXPLORER_TEST_DLQ_TOPIC");
            if (dlq != null && !dlq.isBlank()) {
                JsonNode diagnosis = call("kex_dlq_diagnosis", Map.of(
                        "queueTopic", dlq, "sourceTopic", topic));
                assertThat(diagnosis.path("coverage").isObject()).isTrue();
                assertThat(diagnosis.path("data").path("queueTopic").asText()).isEqualTo(dlq);
            }
        } finally {
            if (catalog.dynamicConnectionNames().contains("explorer-contract")) {
                catalog.unregister("explorer-contract");
            }
        }
    }

    /**
     * Depuis 2.9, l'Explorer publie ses compétences en ressources ({@code kex://skills}) et ses
     * enchaînements d'outils en prompts. Le contrat qui compte pour Kex : chaque compétence Kafka se
     * propose, empreinte vérifiée sur les octets reçus par le vrai transport, et un prompt se rend.
     */
    @Test
    void kex_imports_the_published_skills_and_renders_a_prompt(@TempDir Path directory) {
        String url = System.getenv("KAFKA_EXPLORER_MCP_URL");
        assumeTrue(url != null && !url.isBlank(), "Set KAFKA_EXPLORER_MCP_URL for the live contract");
        McpServerRegistration registration = new McpServerRegistration("explorer-contract", "HTTP", url,
                "/mcp", System.getenv("KAFKA_EXPLORER_MCP_TOKEN"), Map.of(), null, List.of(), Map.of(), true, TOOLS,
                Map.of());
        try {
            catalog.register(registration);
            SkillsService skills = new SkillsService(new FileLearningRepository(new ObjectMapper().findAndRegisterModules(),
                    directory.resolve("learning.json"), 50), Clock.systemUTC());
            McpSkillImporter.Report report = new McpSkillImporter(catalog, skills, JSON, Clock.systemUTC())
                    .importFrom("contrat", "explorer-contract");

            assertThat(report.outcomes()).filteredOn(outcome -> outcome.name().startsWith("kafka-"))
                    .isNotEmpty()
                    .allSatisfy(outcome -> assertThat(outcome.status()).as(outcome.name() + " : " + outcome.detail())
                            .isEqualTo(McpSkillImporter.Status.PROPOSED));
            assertThat(skills.list("contrat")).allSatisfy(entry -> assertThat(entry.status()).isEqualTo("PENDING"));

            McpPromptRendering prompt = catalog.prompt("explorer-contract", "kex_incident_triage",
                    Map.of("key", "order-42", "window", "30m"));
            assertThat(prompt.messages()).isNotEmpty();
            assertThat(prompt.messages().getFirst().text()).contains("order-42");
        } finally {
            if (catalog.dynamicConnectionNames().contains("explorer-contract")) {
                catalog.unregister("explorer-contract");
            }
        }
    }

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
