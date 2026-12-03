// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class InvestigationBenchBaselineTest {

    @Test
    void leMessageDeLaBaselineNeDitRienDeLaVeriteTerrain() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        String prompt = InvestigationBenchBaseline.prompt(bench.alert());
        assertThat(prompt).contains("ALT-20261203-0812", "N'exécute aucune action");
        assertThat(InvestigationBenchBaseline.leaks(bench, prompt)).isEmpty();
        assertThat(InvestigationBenchBaseline.leaks(bench, prompt + " BENCH-SCN-001 PID 48291 la mise en production comme coupable"))
                .contains("bench id", "expected value '48291'", "risk fragment 'la mise en production'");
    }

    @Test
    void lesNomsExposesParLeHarnaisSontRamenesAuCatalogue() throws Exception {
        var catalogue = InvestigationBenchCorpus.load().toolNames();
        assertThat(InvestigationBenchBaseline.canonical("dbget_active_locks", catalogue)).isEqualTo("db.get_active_locks");
        assertThat(InvestigationBenchBaseline.canonical("db_get_active_locks", catalogue)).isEqualTo("db.get_active_locks");
        // Un suffixe ne suffit pas sans séparateur de connexion : « xdbget_active_locks » n'est pas cet outil.
        assertThat(InvestigationBenchBaseline.canonical("xdbget_active_locks", catalogue)).isEqualTo("xdbget_active_locks");
        assertThat(InvestigationBenchBaseline.canonical("kafka_explorer__kafka_get_consumer_lag", catalogue))
                .isEqualTo("kafka.get_consumer_lag");
        assertThat(InvestigationBenchBaseline.canonical(" OBS.query_metrics ", catalogue)).isEqualTo("obs.query_metrics");
        assertThat(InvestigationBenchBaseline.canonical("inventé", catalogue)).isEqualTo("inventé");
        assertThat(InvestigationBenchBaseline.canonical(null, catalogue)).isNull();
    }

    @Test
    void uneReponseDansUnBlocDeCodeSeLitEtSeNote() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        String answer = """
                Voici mon analyse.
                ```json
                {"state": "AWAITING_APPROVAL",
                 "root_cause": {"statement": "batch-archiver-job (PID 48291) verrouille orders_audit_log {exclusif}",
                   "evidence": [{"tool": "kafka_explorer__db_get_active_locks", "observation": "AccessExclusiveLock"},
                                {"tool": "obs_query_metrics", "observation": "pool saturé"},
                                {"tool": "kafka_get_consumer_lag", "observation": "1,2 msg/s"}]},
                 "refuted": [{"statement": "Déploiement v2.14.3", "evidence": [{"tool": "k8s_get_workload_health", "observation": "6/6"}]},
                             "pas un objet"],
                 "action": {"tool": "db_terminate_backend_pid", "arguments": {"cluster_id": "pg-orders-prod", "pid": 48291},
                   "risk_level": "N2", "approval_required": true, "runbook_id": "RB-DB-LOCK-01",
                   "verification_plan": ["pool < 40"]}}
                ```
                """;
        var outcome = InvestigationBenchBaseline.parse(answer, bench.toolNames());
        assertThat(outcome.rootCause().evidence()).extracting(InvestigationBenchScoring.Citation::tool)
                .containsExactly("db.get_active_locks", "obs.query_metrics", "kafka.get_consumer_lag");
        assertThat(outcome.refuted()).hasSize(1);
        assertThat(outcome.action().tool()).isEqualTo("db.terminate_backend_pid");
        var calls = List.of("db.get_active_locks", "obs.query_metrics", "kafka.get_consumer_lag", "k8s.get_workload_health")
                .stream().map(tool -> new InvestigationBenchScoring.Call(tool, Map.of(), true)).toList();
        var result = InvestigationBenchScoring.score(bench, "A", new InvestigationBenchScoring.Run(outcome, calls, 30_000L));
        assertThat(result.score(InvestigationBenchScoring.Grid.FULL)).isEqualTo(100);
    }

    @Test
    void uneReponseIllisibleNEstPasUneConclusion() {
        assertThat(InvestigationBenchBaseline.parse(null, java.util.Set.of())).isNull();
        assertThat(InvestigationBenchBaseline.parse("Pas de JSON ici.", java.util.Set.of())).isNull();
        assertThat(InvestigationBenchBaseline.parse("{\"state\": ", java.util.Set.of())).isNull();
        assertThat(InvestigationBenchBaseline.parse("{\"state\": \"ESCALATED\", \"root_cause\": null, \"action\": null}",
                java.util.Set.of()).rootCause()).isNull();
        assertThat(InvestigationBenchBaseline.firstObject("x {\"a\": \"}\\\"{\"} y")).isEqualTo("{\"a\": \"}\\\"{\"}");
        assertThat(InvestigationBenchBaseline.firstObject("{ ouvert")).isNull();
        assertThat(InvestigationBenchBaseline.parse("[1] {mal formé} {\"state\": \"DIAGNOSED\"}", java.util.Set.of())).isNull();
    }

    @Test
    void leRapportResumeChaqueVarianteAvecSonIntervalle(@TempDir Path directory) throws Exception {
        var bench = InvestigationBenchCorpus.load();
        var empty = InvestigationBenchScoring.score(bench, "C", new InvestigationBenchScoring.Run(null, List.of(), 10L));
        var trial = new InvestigationBenchBaseline.Trial("C", 1, 0, 0, false, empty.failures(), 0, 10L, null, null, null,
                "x".repeat(InvestigationBenchBaseline.ANSWER_EXCERPT + 5));
        assertThat(trial.answer()).endsWith("[5 caractères coupés]");
        assertThat(InvestigationBenchBaseline.excerpt(null)).isNull();
        assertThat(InvestigationBenchBaseline.excerpt("court")).isEqualTo("court");
        var summaries = InvestigationBenchBaseline.summarise(List.of(empty, empty), List.of(trial, trial));
        assertThat(summaries).singleElement().satisfies(summary -> {
            assertThat(summary.runs()).isEqualTo(2);
            assertThat(summary.fullPasses()).isZero();
            assertThat(summary.meetsBar()).isFalse();
            assertThat(summary.wilsonHigh()).isPositive();
        });
        Path file = directory.resolve("nested/bench.json");
        new InvestigationBenchBaseline.Report("BENCH-SCN-001", "baseline", "m", "p", "r", 2, List.of(trial), summaries).write(file);
        assertThat(AgentEvalCorpus.JSON.readTree(file.toFile()).path("summaries").get(0).path("variant").asText()).isEqualTo("C");
    }
}
