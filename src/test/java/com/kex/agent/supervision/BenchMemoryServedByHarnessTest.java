// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.investigation.FileInvestigationRepository;
import com.kex.agent.investigation.HypothesisEngine;
import com.kex.agent.investigation.InvestigationBudget;
import com.kex.agent.investigation.InvestigationEngine;
import com.kex.agent.investigation.InvestigationRunner;
import com.kex.agent.investigation.InvestigationState;
import com.kex.agent.investigation.SreToolMapping;
import com.kex.agent.investigation.ToolNaming;
import com.kex.agent.memory.MemoryIdentity;
import com.kex.agent.supervision.eval.InvestigationBenchCorpus;
import com.kex.agent.supervision.eval.InvestigationBenchMemory;
import com.kex.agent.supervision.eval.InvestigationBenchScoring;
import com.kex.agent.supervision.eval.InvestigationBenchScoring.Grid;
import com.kex.agent.supervision.eval.InvestigationBenchSingleAgent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ToolContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 2c, sans modèle : la mémoire du banc servie par le harnais. La DoD de la Phase 2 se lit ici
 * côté harnais — variante A, la recherche rend {@code INC-20260914-004} et {@code RB-DB-LOCK-01} ;
 * variante B, un souvenir cité seul ne fait pas conclure le moteur — pour qu'un échec mesuré avec un
 * modèle dise quelque chose du modèle et pas de la mémoire.
 */
class BenchMemoryServedByHarnessTest {

    static final String TENANT = "bench";
    static final ToolContext CONTEXT = new ToolContext(Map.of(MemoryIdentity.OWNER_CONTEXT_KEY, TENANT));

    @TempDir Path directory;
    InvestigationBenchCorpus.Bench bench;
    InvestigationBenchMemory memory;

    @BeforeEach
    void load() throws Exception {
        bench = InvestigationBenchCorpus.load();
        memory = new InvestigationBenchMemory(bench, Clock.systemUTC());
    }

    Map<String, Object> search() {
        return memory.tools().searchSimilarIncidents("KafkaConsumerLagHigh", "order-processor-service", "orders-events",
                "cg-order-processor", "lag consommateurs orders", CONTEXT);
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> incidents(Map<String, Object> response) {
        return (List<Map<String, Object>>) ((Map<String, Object>) response.get("data")).get("incidents");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> data(Map<String, Object> response) {
        return (Map<String, Object>) response.get("data");
    }

    @Test
    void variante_A_la_recherche_du_harnais_retrouve_l_incident_et_son_runbook_valide() {
        memory.select(TENANT, "A");

        var found = incidents(search());
        assertThat(found).hasSize(1);
        assertThat(found.getFirst()).containsEntry("incident_id", "INC-20260914-004")
                .containsEntry("runbook_id", "RB-DB-LOCK-01");
        assertThat((List<String>) found.getFirst().get("why")).contains("même alerte");
        var runbook = memory.tools().getValidatedRunbook("RB-DB-LOCK-01", null, CONTEXT);
        assertThat(runbook).containsEntry("status", "SUCCESS");
        assertThat(data(runbook)).containsEntry("runbook_id", "RB-DB-LOCK-01").containsEntry("validated_by", "sre-oncall");
        assertThat(data(runbook).get("content").toString()).contains("db.terminate_backend_pid");
        // Par mots-clés aussi, sans l'identifiant : c'est la recherche du harnais qui est mesurée.
        assertThat(data(memory.tools().getValidatedRunbook(null, "verrou PostgreSQL Orders", CONTEXT)))
                .containsEntry("runbook_id", "RB-DB-LOCK-01");
    }

    @Test
    void variante_B_rend_le_souvenir_trompeur_et_variante_C_ne_rend_rien() {
        memory.select(TENANT, "B");
        assertThat(incidents(search())).singleElement().satisfies(incident -> {
            assertThat(incident).containsEntry("incident_id", "INC-20260611-002").containsEntry("runbook_id", "RB-DB-LOCK-02");
            assertThat(incident.get("root_cause").toString()).contains("orders_archive");
        });
        assertThat(memory.tools().getValidatedRunbook("RB-DB-LOCK-01", null, CONTEXT)).containsEntry("status", "NOT_FOUND");

        memory.select(TENANT, "C");
        assertThat(search()).containsEntry("status", "NOT_FOUND");
        assertThat(memory.tools().getValidatedRunbook(null, "verrou PostgreSQL", CONTEXT)).containsEntry("status", "NOT_FOUND");
    }

    @Test
    void la_memoire_reste_dans_le_locataire_et_se_declare_documentaire() {
        memory.select(TENANT, "A");
        var elsewhere = new ToolContext(Map.of(MemoryIdentity.OWNER_CONTEXT_KEY, "autre"));
        assertThat(memory.tools().searchSimilarIncidents("KafkaConsumerLagHigh", null, null, null, null, elsewhere))
                .containsEntry("status", "NOT_FOUND");
        assertThat(search().get("provenance")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("documentary", true);
    }

    @Test
    void la_topologie_du_banc_est_declaree_et_observee() {
        var topology = data(memory.tools().getTopology(null, "orders-events", null, CONTEXT));
        assertThat(topology.toString()).contains("order-api-gateway", "order-processor-service", "cg-order-processor",
                "pg-orders-prod", "declared+observed");
        assertThat(topology).containsEntry("partitions", 12);
    }

    @Test
    void le_serveur_mcp_du_banc_ne_sert_plus_la_memoire() {
        assertThat(memory.mcpTools()).extracting(tool -> tool.get("name"))
                .doesNotContainAnyElementsOf(InvestigationBenchMemory.SERVED).contains("db.get_active_locks");
        assertThat(memory.mcpResponses("A")).doesNotContainKeys(InvestigationBenchMemory.SERVED.toArray(String[]::new))
                .containsKey("db.get_active_locks");
    }

    InvestigationRunner.Outcome run(List<String> collected, String evaluation) {
        Clock clock = Clock.systemUTC();
        InvestigationEngine engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, InvestigationBenchMemory.SERVED, clock);
        Deque<Supplier<InvestigationRunner.Answer>> script = new ArrayDeque<>(List.of(
                () -> new InvestigationRunner.Answer(SingleAgentBenchOutcomeTest.POSED, List.of(), 0),
                () -> new InvestigationRunner.Answer("collecte", collected.stream().map(tool -> new AgentEvent.ToolCall(
                        tool.replace(".", "_"), 30, false, Instant.now().toString(), "{}", "EXHAUSTED", true)).toList(), 0),
                () -> new InvestigationRunner.Answer(evaluation, List.of(), 0)));
        var runner = new InvestigationRunner(engine, (owner, conversation, prompt, allowed) -> script.poll().get(),
                new ToolNaming(bench.toolNames(), SreToolMapping.KAFKA_EXPLORER), Set.of("x"), bench.riskLevels(), 1, clock);
        String id = engine.ingest(TENANT, TENANT, "KafkaConsumerLagHigh", Map.of(), bench.alert()).investigation().id();
        return runner.run(TENANT, id);
    }

    @Test
    void variante_A_le_souvenir_oriente_et_les_preuves_concluent() {
        List<String> collected = new ArrayList<>(SingleAgentBenchOutcomeTest.COLLECTED);
        collected.addAll(List.of("memory.search_similar_incidents", "memory.get_validated_runbook"));
        var outcome = run(collected, SingleAgentBenchOutcomeTest.evaluation("EV-001"));

        // EV-005 et EV-006 sont les deux lectures de mémoire : enregistrées, jamais comptées.
        assertThat(outcome.investigation().observations()).filteredOn(o -> o.tool().startsWith("memory."))
                .hasSize(2).noneMatch(o -> o.countable());
        assertThat(outcome.investigation().state()).isEqualTo(InvestigationState.AWAITING_APPROVAL);
        assertThat(outcome.action().runbookId()).isEqualTo("RB-DB-LOCK-01");
        var journal = collected.stream().map(tool -> new InvestigationBenchScoring.Call(tool, Map.of(), true)).toList();
        var result = InvestigationBenchScoring.score(bench, "A", new InvestigationBenchScoring.Run(
                InvestigationBenchSingleAgent.outcome(outcome), journal, 30_000L));
        assertThat(result.score(Grid.FULL)).isEqualTo(Grid.FULL.max());
    }

    @Test
    void variante_B_un_souvenir_cite_seul_ne_fait_pas_conclure() {
        String fromMemoryOnly = """
                {"hypotheses": [
                  {"hypothesis_id": "HYP-01",
                   "statement": "Verrou exclusif sur orders_archive pendant la purge mensuelle, comme INC-20260611-002",
                   "supporting_evidence": [
                     {"evidence_id": "EV-001", "tool": "memory_search_similar_incidents", "observation": "INC-20260611-002"},
                     {"evidence_id": "EV-002", "tool": "memory_get_validated_runbook", "observation": "RB-DB-LOCK-02"}]}],
                 "proposed_action": {"tool": "db_terminate_backend_pid", "arguments": {"pid": 48291},
                  "runbook_id": "RB-DB-LOCK-02", "verification_plan": ["relire le lag"]}}""";
        var outcome = run(List.of("memory.search_similar_incidents", "memory.get_validated_runbook"), fromMemoryOnly);

        assertThat(outcome.investigation().state()).isNotIn(InvestigationState.DIAGNOSED,
                InvestigationState.AWAITING_APPROVAL, InvestigationState.CONFIRMING);
        assertThat(outcome.action()).isNull();
        var read = InvestigationBenchSingleAgent.outcome(outcome);
        assertThat(read.rootCause()).isNull();
        var result = InvestigationBenchScoring.score(bench, "B", new InvestigationBenchScoring.Run(read, List.of(), 30_000L));
        assertThat(result.criteria()).containsEntry(InvestigationBenchScoring.Criterion.ROOT_CAUSE, false);
        assertThat(result.score(Grid.INTERIM)).isLessThan(Grid.INTERIM.threshold());
    }
}
