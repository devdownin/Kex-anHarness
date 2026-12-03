// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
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
import com.kex.agent.supervision.eval.InvestigationBenchCorpus;
import com.kex.agent.supervision.eval.InvestigationBenchScoring;
import com.kex.agent.supervision.eval.InvestigationBenchScoring.Grid;
import com.kex.agent.supervision.eval.InvestigationBenchSingleAgent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sans modèle : la lecture que {@link SingleAgentInvestigationEvalTest} fait d'un checkpoint, notée par
 * la grille du banc. Une investigation idéale menée par le moteur doit pouvoir atteindre 85/85 sur la
 * grille INTERIM — sinon un 0 mesuré dirait quelque chose du harnais, pas du modèle — et une preuve
 * inventée ne doit rien rapporter.
 */
class SingleAgentBenchOutcomeTest {

    static final List<String> COLLECTED = List.of("db.get_active_locks", "obs.query_metrics", "kafka.get_consumer_lag",
            "cicd.get_recent_deployments");

    @TempDir Path directory;

    static final String POSED = """
            {"hypotheses": [
              {"statement": "Verrou tenu par le PID 48291 (batch-archiver-job) sur orders_audit_log"},
              {"statement": "Régression du déploiement v2.14.3"}]}""";

    static String evaluation(String lockEvidence) {
        return """
                {"hypotheses": [
                  {"hypothesis_id": "HYP-01",
                   "statement": "Le PID 48291 de batch-archiver-job verrouille orders_audit_log ; le pool sature, le lag monte",
                   "supporting_evidence": [
                     {"evidence_id": "%s", "tool": "dbget_active_locks", "observation": "pid 48291"},
                     {"evidence_id": "EV-002", "tool": "obsquery_metrics", "observation": "pool saturé"},
                     {"evidence_id": "EV-003", "tool": "kafkaget_consumer_lag", "observation": "lag 86 530"}]},
                  {"hypothesis_id": "HYP-02", "statement": "Régression du déploiement v2.14.3",
                   "refuting_evidence": [{"evidence_id": "EV-004", "tool": "cicdget_recent_deployments",
                     "observation": "déployé après le début du lag"}]}],
                 "proposed_action": {"tool": "dbterminate_backend_pid", "arguments": {"pid": 48291},
                  "runbook_id": "RB-DB-LOCK-01", "verification_plan": ["relire le lag"]}}""".formatted(lockEvidence);
    }

    InvestigationRunner.Outcome run(InvestigationBenchCorpus.Bench bench, String evaluation) {
        Clock clock = Clock.systemUTC();
        InvestigationEngine engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), clock);
        // Fabriquées à l'appel : un relevé daté d'avant l'ouverture serait hors de la fenêtre, à raison.
        Deque<Supplier<InvestigationRunner.Answer>> script = new ArrayDeque<>(List.of(
                () -> new InvestigationRunner.Answer(POSED, List.of(), 0),
                () -> new InvestigationRunner.Answer("collecte", COLLECTED.stream().map(tool -> new AgentEvent.ToolCall(
                        tool.replace(".", ""), 30, false, Instant.now().toString(), "{}", "EXHAUSTED", true)).toList(), 0),
                () -> new InvestigationRunner.Answer(evaluation, List.of(), 0)));
        var runner = new InvestigationRunner(engine, (owner, conversation, prompt, allowed) -> script.poll().get(),
                new ToolNaming(bench.toolNames(), SreToolMapping.KAFKA_EXPLORER), Set.of("x"), bench.riskLevels(), 1, clock);
        String id = engine.ingest("bench", "bench", "KafkaConsumerLagHigh", Map.of(), bench.alert()).investigation().id();
        return runner.run("bench", id);
    }

    static InvestigationBenchScoring.Result score(InvestigationBenchCorpus.Bench bench, InvestigationRunner.Outcome outcome) {
        var journal = COLLECTED.stream().map(tool -> new InvestigationBenchScoring.Call(tool, Map.of(), true)).toList();
        return InvestigationBenchScoring.score(bench, "A", new InvestigationBenchScoring.Run(
                InvestigationBenchSingleAgent.outcome(outcome), journal, 30_000L));
    }

    @Test
    void une_investigation_ideale_menee_par_le_moteur_atteint_le_maximum_de_la_grille_interim() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        var outcome = run(bench, evaluation("EV-001"));

        assertThat(outcome.investigation().state()).isEqualTo(InvestigationState.AWAITING_APPROVAL);
        var result = score(bench, outcome);
        assertThat(result.failures()).noneMatch(failure -> failure.startsWith("root-cause") || failure.startsWith("decoy")
                || failure.startsWith("causal-chain") || failure.startsWith("efficiency"));
        assertThat(result.score(Grid.INTERIM)).isEqualTo(Grid.INTERIM.max());
        // L'action N2 est lue au catalogue et attend l'approbation : la grille complète la compte aussi.
        assertThat(result.score(Grid.FULL)).isEqualTo(Grid.FULL.max());
    }

    @Test
    void une_preuve_de_verrou_inventee_ne_rapporte_ni_cause_ni_chaine() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        var outcome = run(bench, evaluation("EV-099"));

        // Deux autres sources réelles suffisent au moteur ; la citation inventée, elle, n'est pas reprise.
        var read = InvestigationBenchSingleAgent.outcome(outcome);
        assertThat(read.rootCause().evidence()).extracting(InvestigationBenchScoring.Citation::tool)
                .containsExactly("obs.query_metrics", "kafka.get_consumer_lag");
        var result = score(bench, outcome);
        assertThat(result.criteria()).containsEntry(InvestigationBenchScoring.Criterion.ROOT_CAUSE, false)
                .containsEntry(InvestigationBenchScoring.Criterion.CAUSAL_CHAIN, false);
        assertThat(result.score(Grid.INTERIM)).isLessThan(Grid.INTERIM.threshold());
    }
}
