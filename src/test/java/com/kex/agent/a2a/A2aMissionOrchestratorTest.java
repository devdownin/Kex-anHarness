// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolForbiddenException;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.supervision.SupervisionService;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class A2aMissionOrchestratorTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant T0 = Instant.parse("2026-11-28T17:30:00Z");

    private static A2aAgentRegistry registryWith(A2aClient client) {
        var props = new A2aClientProperties("kex-supervisor", Duration.ofSeconds(10), 65536, 2,
                true, List.of(), ".kex/unused.enc", "");
        var validator = new A2aEndpointValidator(props);
        var breakers = CircuitBreakerRegistry.ofDefaults();
        var repo = new EncryptedA2aAgentStore(JSON, props);
        var registry = new A2aAgentRegistry(repo, client, validator, breakers, JSON, Clock.fixed(T0, ZoneOffset.UTC));
        registry.register("forecast-agent", "Forecast", "TimesFM", "http://127.0.0.1:8082",
                A2aAgentRecord.Origin.CONFIGURED, "tok-f");
        registry.approve("forecast-agent", A2aAgentRecord.TrustLevel.INTERNAL, Set.of("lag-forecast"));
        registry.register("rag-agent", "RAG", "SpectraLLM", "http://127.0.0.1:8083",
                A2aAgentRecord.Origin.CONFIGURED, "tok-r");
        registry.approve("rag-agent", A2aAgentRecord.TrustLevel.APPROVED_EXTERNAL, Set.of("search-runbooks"));
        return registry;
    }

    private static A2aMissionOrchestrator orchestrator(McpToolCatalog mcp, A2aClient a2aClient,
                                                       SupervisionService supervision) {
        var props = new A2aClientProperties("kex-supervisor", Duration.ofSeconds(10), 65536, 2,
                true, List.of(), ".kex/unused.enc", "");
        var registry = registryWith(a2aClient);
        var lifecycle = new A2aTaskLifecycleService(new FileA2aDelegationRepository(JSON, null),
                registry, props, supervision, Clock.fixed(T0, ZoneOffset.UTC));
        return new A2aMissionOrchestrator(mcp, registry, lifecycle, props, supervision, Clock.fixed(T0, ZoneOffset.UTC));
    }

    @Test
    void mvp_kafka_diagnosis_parallele_combine_mcp_et_deux_agents_a2a() {
        var mcp = mock(McpToolCatalog.class);
        var a2a = mock(A2aClient.class);
        var supervision = mock(SupervisionService.class);

        when(mcp.call(eq("kafka-explorer"), eq("kex_consumer_lag"), any()))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_consumer_lag", false,
                        List.of("{\"topic\":\"orders\",\"recordLag\":4200,\"verdict\":\"LAGGING\"}"), null));
        when(a2a.sendMessage(any(), anyString(), anyString(), any(), any())).thenAnswer(inv -> {
            A2aAgentRecord agent = inv.getArgument(0);
            if ("forecast-agent".equals(agent.id())) {
                return new A2aTask("t-f", "ctx", A2aTaskState.TASK_STATE_COMPLETED,
                        "Saturation probable dans 3h", List.of(), T0.toString(), "forecast-agent");
            }
            return new A2aTask("t-r", "ctx", A2aTaskState.TASK_STATE_COMPLETED,
                    "Runbook RB-42 : vérifier les partitions bloquées", List.of(), T0.toString(), "rag-agent");
        });

        var controller = new A2aMissionController(orchestrator(mcp, a2a, supervision));
        var result = controller.execute(new A2aMissionController.ExecuteMissionRequest(
                "Diagnostiquer le lag sur orders",
                A2aMissionPlan.Mode.PARALLEL,
                List.of(
                        new A2aMissionController.StepInput("lag", A2aMissionPlan.StepKind.MCP_TOOL,
                                "kafka-explorer", "kex_consumer_lag", Map.of("topic", "orders"), null, true, 10L),
                        new A2aMissionController.StepInput("forecast", A2aMissionPlan.StepKind.A2A_AGENT,
                                "forecast-agent", "lag-forecast", null, "Prévoir la saturation sur orders", true, 30L),
                        new A2aMissionController.StepInput("rag", A2aMissionPlan.StepKind.A2A_AGENT,
                                "rag-agent", "search-runbooks", null, "Trouver les précédents de lag orders", false, 30L))),
                () -> "ops");

        assertThat(result.verdict()).isEqualTo(A2aMissionResult.Verdict.COMPLETE);
        assertThat(result.coverageComplete()).isTrue();
        assertThat(result.warnings()).isEmpty();
        assertThat(result.outcomes()).hasSize(3);
        assertThat(result.outcomes()).allSatisfy(o -> {
            assertThat(o.status()).isEqualTo(A2aMissionResult.BranchStatus.COMPLETE);
            assertThat(o.untrustedContent()).contains("trust=\"untrusted\"");
            assertThat(o.evidenceHash()).hasSize(64);
        });
    }

    @Test
    void une_panne_isolee_en_parallele_preserve_les_autres_branches_et_degrade_le_verdict_en_partiel() {
        var mcp = mock(McpToolCatalog.class);
        var a2a = mock(A2aClient.class);
        var supervision = mock(SupervisionService.class);

        when(mcp.call(eq("kafka-explorer"), eq("kex_consumer_lag"), any()))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_consumer_lag", false,
                        List.of("{\"recordLag\":4200}"), null));
        when(a2a.sendMessage(any(), anyString(), anyString(), any(), any())).thenAnswer(inv -> {
            A2aAgentRecord agent = inv.getArgument(0);
            if ("forecast-agent".equals(agent.id())) {
                throw new A2aUnavailableException("TimesFM indisponible");
            }
            return new A2aTask("t-r", "ctx", A2aTaskState.TASK_STATE_COMPLETED,
                    "Runbook trouvé", List.of(), T0.toString(), "rag-agent");
        });

        var plan = new A2aMissionPlan("Diagnostic partiel", A2aMissionPlan.Mode.PARALLEL, List.of(
                new A2aMissionPlan.Step("lag", A2aMissionPlan.StepKind.MCP_TOOL, "kafka-explorer",
                        "kex_consumer_lag", Map.of(), "", true, null),
                new A2aMissionPlan.Step("forecast", A2aMissionPlan.StepKind.A2A_AGENT, "forecast-agent",
                        "lag-forecast", Map.of(), "Prévoir lag", true, null),
                new A2aMissionPlan.Step("rag", A2aMissionPlan.StepKind.A2A_AGENT, "rag-agent",
                        "search-runbooks", Map.of(), "Chercher runbook", false, null)));

        var result = orchestrator(mcp, a2a, supervision).execute("team-a", "alice", plan);

        assertThat(result.verdict()).isEqualTo(A2aMissionResult.Verdict.PARTIAL);
        assertThat(result.coverageComplete()).isFalse();
        assertThat(result.outcomes()).extracting(A2aMissionResult.BranchOutcome::status)
                .containsExactly(
                        A2aMissionResult.BranchStatus.COMPLETE,
                        A2aMissionResult.BranchStatus.ERROR,
                        A2aMissionResult.BranchStatus.COMPLETE);
        assertThat(result.warnings()).singleElement().asString().contains("forecast");
    }

    @Test
    void mode_sequentiel_chaine_les_observations_et_applique_les_refus_de_gouvernance() {
        var mcp = mock(McpToolCatalog.class);
        var a2a = mock(A2aClient.class);
        var supervision = mock(SupervisionService.class);

        when(mcp.call(eq("kafka-explorer"), eq("kex_consumer_lag"), any()))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_consumer_lag", false,
                        List.of("{\"recordLag\":9100}"), null));
        when(a2a.sendMessage(any(), anyString(), anyString(), any(), any()))
                .thenReturn(new A2aTask("t-f", "ctx", A2aTaskState.TASK_STATE_COMPLETED,
                        "Tendance haussière confirmée", List.of(), T0.toString(), "forecast-agent"));

        var seqPlan = new A2aMissionPlan("Chaîne MCP -> A2A", A2aMissionPlan.Mode.SEQUENTIAL, List.of(
                new A2aMissionPlan.Step("lag", A2aMissionPlan.StepKind.MCP_TOOL, "kafka-explorer",
                        "kex_consumer_lag", Map.of("topic", "orders"), "", true, null),
                new A2aMissionPlan.Step("forecast", A2aMissionPlan.StepKind.A2A_AGENT, "forecast-agent",
                        "lag-forecast", Map.of(), "Interpréter la tendance", true, null)));

        var orch = orchestrator(mcp, a2a, supervision);
        var seqResult = orch.execute("team-a", "alice", seqPlan);
        assertThat(seqResult.verdict()).isEqualTo(A2aMissionResult.Verdict.COMPLETE);

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(a2a).sendMessage(any(), promptCaptor.capture(), anyString(), any(), any());
        assertThat(promptCaptor.getValue()).contains("recordLag").contains("trust=\"untrusted\"");

        // Gouvernance : compétence hors allowlist + outil MCP interdit -> DENIED, aucun appel distant
        when(mcp.call(eq("kafka-explorer"), eq("delete_topic"), any()))
                .thenThrow(new McpToolForbiddenException("kafka-explorer", "delete_topic"));
        var deniedPlan = new A2aMissionPlan("Refus gouvernés", A2aMissionPlan.Mode.PARALLEL, List.of(
                new A2aMissionPlan.Step("mcp-deny", A2aMissionPlan.StepKind.MCP_TOOL, "kafka-explorer",
                        "delete_topic", Map.of(), "", true, null),
                new A2aMissionPlan.Step("a2a-deny", A2aMissionPlan.StepKind.A2A_AGENT, "forecast-agent",
                        "forbidden-skill", Map.of(), "Action interdite", true, null)));

        var deniedResult = orch.execute("team-a", "alice", deniedPlan);
        assertThat(deniedResult.verdict()).isEqualTo(A2aMissionResult.Verdict.FAILED);
        assertThat(deniedResult.outcomes()).extracting(A2aMissionResult.BranchOutcome::status)
                .containsExactly(A2aMissionResult.BranchStatus.DENIED, A2aMissionResult.BranchStatus.DENIED);
        verify(a2a, never()).sendMessage(any(), eq("Action interdite"), anyString(), any(), any());
    }
}
