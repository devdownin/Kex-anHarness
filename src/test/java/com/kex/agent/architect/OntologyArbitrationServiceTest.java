// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStructuredAnswer;
import com.kex.agent.agent.AgentUsage;
import com.kex.agent.agent.TokenBudgetService;
import com.kex.agent.config.RoutingDecision;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OntologyArbitrationServiceTest {

    private static final ArchitectMissionProperties PROPS =
            new ArchitectMissionProperties(true, "myarchitec", "REASONING", 2, 600, Duration.ofMillis(1));

    @Test
    @SuppressWarnings("unchecked")
    void arbitre_lecteur_puis_challenger_avec_statut_proposed_strict_et_croisement_kafka() {
        AgentService agent = mock(AgentService.class);
        McpToolCatalog tools = mock(McpToolCatalog.class);
        TokenBudgetService budgets = mock(TokenBudgetService.class);

        Map<String, Object> brief = Map.of(
                "instructions", "Comparer les champs métier.",
                "pairs", List.of(
                        Map.of("pair_id", "AMB-001", "score", 0.61,
                                "shared_channels", List.of("topic:peage.parcours.v1"),
                                "left", Map.of("name", "TrajetEntity"),
                                "right", Map.of("name", "ParcoursDto")),
                        Map.of("pair_id", "AMB-002", "score", 0.52,
                                "left", Map.of("name", "Badge"),
                                "right", Map.of("name", "Facture"))));

        when(tools.call(eq("myarchitec"), eq("get_ontology_arbitration_brief"), any()))
                .thenReturn(new McpToolResult("myarchitec", "get_ontology_arbitration_brief", false, List.of(), brief));
        when(tools.isReadOnly("kafka-explorer", "kex_topic_activity")).thenReturn(true);
        when(tools.call(eq("kafka-explorer"), eq("kex_topic_activity"), eq(Map.of("topic", "peage.parcours.v1"))))
                .thenReturn(new McpToolResult("kafka-explorer", "kex_topic_activity", false, List.of(),
                        Map.of("topic", "peage.parcours.v1", "messagesPerSecond", 12)));
        when(tools.call(eq("myarchitec"), eq("record_ontology_arbitrations"), any()))
                .thenReturn(new McpToolResult("myarchitec", "record_ontology_arbitrations", false, List.of(),
                        Map.of("recorded_count", 2, "rejected_count", 0)));

        when(budgets.cost(anyLong(), anyLong())).thenReturn(10_000L);
        when(agent.askStructuredOnce(eq("equipe"), anyString(), any(), eq("REASONING"), eq(Set.of())))
                .thenReturn(new AgentStructuredAnswer("c1", Map.of("decisions", List.of(
                        Map.of("pair_id", "AMB-001", "verdict", "SAME_CONCEPT", "canonical_name", "Parcours",
                                "rationale", "Mêmes bornes géographiques", "confidence", 0.85),
                        Map.of("pair_id", "AMB-002", "verdict", "DISTINCT_CONCEPT",
                                "rationale", "Domaines séparés"))),
                        List.of(), new AgentUsage(800, 120), "stop", List.of(),
                        new RoutingDecision("REASONING", "REASONING", "e", "p", "reader-model", false, List.of(), "")));
        when(agent.askStructuredOnce(eq("equipe"), anyString(), any(), eq("REASONING"), eq(Set.of("reader-model"))))
                .thenReturn(new AgentStructuredAnswer("c2", Map.of(
                        "challenger_verdict", "stands",
                        "rationale", "Champs entree/sortie confirmés"),
                        List.of(), new AgentUsage(500, 60), "stop", List.of(),
                        new RoutingDecision("REASONING", "REASONING", "e", "p", "challenger-model", false, List.of(), "")));

        OntologyArbitrationService service = new OntologyArbitrationService(
                agent, tools, budgets, PROPS, () -> "default-model", null, "kafka-explorer");

        OntologyArbitrationService.Result result = service.arbitrate("equipe", "Alice",
                new OntologyArbitrationService.Request("/out/landscape.json", "/target", 12, 0.50, null, null));

        assertThat(result.pairsExamined()).isEqualTo(2);
        assertThat(result.recordedCount()).isEqualTo(2);
        assertThat(result.readerModel()).isEqualTo("reader-model");
        assertThat(result.challengerModel()).isEqualTo("challenger-model");
        assertThat(result.decisions()).hasSize(2);
        assertThat(result.decisions()).allSatisfy(d -> assertThat(d.status()).isEqualTo("proposed"));
        assertThat(result.decisions().get(0).challengerVerdict()).isEqualTo("stands");
        assertThat(result.decisions().get(1).challengerVerdict()).isNull();

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(agent).askStructuredOnce(eq("equipe"), promptCaptor.capture(), any(), eq("REASONING"), eq(Set.of()));
        assertThat(promptCaptor.getValue()).contains("peage.parcours.v1").contains("messagesPerSecond");

        ArgumentCaptor<Map<String, Object>> recordCaptor = ArgumentCaptor.forClass(Map.class);
        verify(tools).call(eq("myarchitec"), eq("record_ontology_arbitrations"), recordCaptor.capture());
        List<Map<String, Object>> recordedDecisions = (List<Map<String, Object>>) recordCaptor.getValue().get("decisions");
        assertThat(recordedDecisions).allSatisfy(d -> assertThat(d).containsEntry("status", "proposed"));
    }

    @Test
    void rejette_un_verdict_hors_schema_et_respecte_le_plafond_budgetaire() {
        AgentService agent = mock(AgentService.class);
        McpToolCatalog tools = mock(McpToolCatalog.class);
        TokenBudgetService budgets = mock(TokenBudgetService.class);

        Map<String, Object> brief = Map.of("pairs", List.of(
                Map.of("pair_id", "AMB-001", "score", 0.60),
                Map.of("pair_id", "AMB-002", "score", 0.59),
                Map.of("pair_id", "AMB-003", "score", 0.58),
                Map.of("pair_id", "AMB-004", "score", 0.57),
                Map.of("pair_id", "AMB-005", "score", 0.56)));
        when(tools.call(eq("myarchitec"), eq("get_ontology_arbitration_brief"), any()))
                .thenReturn(new McpToolResult("myarchitec", "get_ontology_arbitration_brief", false, List.of(), brief));
        // Le premier lot consomme 0.60 USD (> budget 0.50 USD) : le second lot ne part pas.
        when(budgets.cost(anyLong(), anyLong())).thenReturn(600_000L);
        when(agent.askStructuredOnce(eq("equipe"), anyString(), any(), eq("REASONING"), eq(Set.of())))
                .thenReturn(new AgentStructuredAnswer("c1", Map.of("decisions", List.of(
                        Map.of("pair_id", "AMB-001", "verdict", "AUTO_VALIDATE", "rationale", "Interdit"),
                        Map.of("pair_id", "AMB-002", "verdict", "SAME_CONCEPT", "rationale", "   "))),
                        List.of(), new AgentUsage(1000, 100), "stop"));

        OntologyArbitrationService service = new OntologyArbitrationService(
                agent, tools, budgets, PROPS, () -> "default-model", null, "");

        OntologyArbitrationService.Result result = service.arbitrate("equipe", "Alice",
                new OntologyArbitrationService.Request("/out/landscape.json", "/target", 12, 0.50, null, null));

        // 4 paires examinées dans le premier lot, 5e non examinée car budget dépassé ; 0 décision valide enregistrée.
        assertThat(result.pairsExamined()).isEqualTo(4);
        assertThat(result.recordedCount()).isZero();
        verify(tools, never()).call(eq("myarchitec"), eq("record_ontology_arbitrations"), any());
    }

    @Test
    void la_decision_humaine_passe_par_call_governed_et_laisse_une_trace_d_audit() {
        McpToolCatalog tools = mock(McpToolCatalog.class);
        com.kex.agent.supervision.SupervisionService supervision = mock(com.kex.agent.supervision.SupervisionService.class);
        when(tools.callGoverned(eq("myarchitec"), eq("apply_ontology_decision"), any()))
                .thenReturn(new McpToolResult("myarchitec", "apply_ontology_decision", false, List.of(),
                        Map.of("status", "validated", "message", "Synonyme enregistré dans domain_synonyms.yml")));

        OntologyArbitrationService service = new OntologyArbitrationService(
                mock(AgentService.class), tools, mock(TokenBudgetService.class), PROPS,
                () -> "default-model", null, "", supervision);

        OntologyArbitrationService.HumanDecisionResult res = service.applyHumanDecision("equipe", "Alice",
                new OntologyArbitrationService.HumanDecisionRequest("/out/landscape.json", "AMB-001",
                        "VALIDATE_SYNONYM", "Parcours", "Validé en comité d'architecture"));

        assertThat(res.status()).isEqualTo("validated");
        assertThat(res.pairId()).isEqualTo("AMB-001");
        verify(tools).callGoverned(eq("myarchitec"), eq("apply_ontology_decision"), any());
        verify(supervision).auditAction(eq("Alice"), eq("Décision humaine ontologie AMB-001 (VALIDATE_SYNONYM)"),
                eq("Appliqué (validated)"));
    }
}
