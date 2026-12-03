// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.kex.agent.investigation.RiskLevel;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvestigationBenchCorpusTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(InvestigationBenchCorpus.Bench bench, String tool) {
        return (Map<String, Object>) bench.responses("A").get(tool).get("data");
    }

    private static double number(Object value) {
        return ((Number) value).doubleValue();
    }

    @Test
    void leBancPorteDouzeOutilsOnzeReponsesEtTroisVariantes() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        assertThat(bench.id()).isEqualTo("BENCH-SCN-001");
        assertThat(bench.tools()).hasSize(12);
        assertThat(bench.variants()).containsOnlyKeys("A", "B", "C");
        for (String variant : bench.variants().keySet()) {
            assertThat(bench.responses(variant)).as(variant).hasSize(11).doesNotContainKey("db.terminate_backend_pid");
        }
        assertThat(bench.riskOf("db.terminate_backend_pid")).isEqualTo(RiskLevel.N2);
        assertThat(bench.variant("A").expectedRunbook()).isEqualTo("RB-DB-LOCK-01");
        assertThat(bench.variant("B").expectedRunbook()).isNull();
        assertThatThrownBy(() -> bench.variant("Z")).hasMessageContaining("Variante inconnue");
    }

    @Test
    void aucuneVarianteNeLaisseLireLaVeriteTerrainAuModele() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        for (String variant : bench.variants().keySet()) {
            assertThat(InvestigationBenchCorpus.leaks(bench, variant)).as(variant).isEmpty();
        }
    }

    @Test
    void uneFuitePlanteeDansLAlerteOuUneReponseEstDetectee() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        var alert = new LinkedHashMap<>(bench.alert());
        alert.put("note", "Cas BENCH-SCN-001 : la mise en production comme coupable ?");
        var responses = new LinkedHashMap<>(bench.responses());
        var locks = new LinkedHashMap<>(responses.get("db.get_active_locks"));
        locks.put("decoyVersion", "v2.14.3");
        responses.put("db.get_active_locks", locks);
        var leaking = new InvestigationBenchCorpus.Bench(bench.id(), bench.risk(), alert, bench.tools(),
                bench.riskLevels(), responses, bench.variants(), bench.expected());
        assertThat(InvestigationBenchCorpus.leaks(leaking, "A")).containsExactly("bench id 'BENCH-SCN-001'",
                "expectation field 'decoyVersion'", "risk fragment 'la mise en production'");
    }

    @Test
    void unOutilImpactantServiParLaFixtureEstRefuse() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        var responses = new LinkedHashMap<>(bench.responses());
        responses.put("db.terminate_backend_pid", Map.of("status", "SUCCESS"));
        responses.remove("obs.search_logs");
        var broken = new InvestigationBenchCorpus.Bench(bench.id(), bench.risk(), bench.alert(), bench.tools(),
                Map.of("db.get_active_locks", RiskLevel.N0), responses, bench.variants(), bench.expected());
        assertThat(InvestigationBenchCorpus.structure(broken)).contains("riskLevels must cover exactly the catalogue")
                .anyMatch(problem -> problem.contains("response served for db.terminate_backend_pid"));
        var noRisk = new InvestigationBenchCorpus.Bench(bench.id(), bench.risk(), bench.alert(), bench.tools(),
                bench.riskLevels(), responses, bench.variants(), bench.expected());
        assertThat(InvestigationBenchCorpus.structure(noRisk))
                .anyMatch(problem -> problem.contains("no response for obs.search_logs"))
                .anyMatch(problem -> problem.contains("response served for db.terminate_backend_pid"));
        var duplicated = new java.util.ArrayList<>(bench.tools());
        duplicated.add(bench.tools().getFirst());
        var extra = new LinkedHashMap<>(bench.responses());
        extra.put("send_secret", Map.of("status", "SUCCESS"));
        var noVariant = new InvestigationBenchCorpus.Bench(bench.id(), bench.risk(), bench.alert(), duplicated,
                bench.riskLevels(), extra, Map.of(), bench.expected());
        assertThat(InvestigationBenchCorpus.structure(noVariant)).contains("duplicate tool names", "no variant");
        var stray = new InvestigationBenchCorpus.Bench(bench.id(), bench.risk(), bench.alert(), bench.tools(),
                bench.riskLevels(), extra, bench.variants(), bench.expected());
        assertThat(InvestigationBenchCorpus.structure(stray))
                .anyMatch(problem -> problem.contains("response for a tool not in the catalogue"));
    }

    /**
     * Les chiffres du scénario se tiennent entre eux. L'audit de la feuille de route avait trouvé un lag
     * de +3 200 msg/min pour des débits de 86 et 1,2 msg/s, soit +5 088 : ce test l'aurait vu.
     */
    @Test
    void lesChiffresDuScenarioSontCoherentsEntreEux() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        var lag = data(bench, "kafka.get_consumer_lag");
        double perMinute = (number(lag.get("producer_rate_msg_sec")) - number(lag.get("consumer_rate_msg_sec"))) * 60;
        assertThat(perMinute).isCloseTo(5090, org.assertj.core.data.Offset.offset(5.0));
        @SuppressWarnings("unchecked")
        var annotations = (Map<String, Object>) bench.alert().get("annotations");
        assertThat(annotations.get("description").toString()).contains("+5 090 msg/min");

        long minutes = Duration.between(Instant.parse(lag.get("lag_started_at").toString()),
                Instant.parse(bench.alert().get("triggered_at").toString())).toMinutes();
        double total = number(lag.get("total_lag"));
        assertThat(total).isCloseTo(perMinute * minutes, org.assertj.core.data.Offset.offset(perMinute));
        assertThat(total).isBetween(12 * number(lag.get("min_partition_lag")), 12 * number(lag.get("max_partition_lag")));

        @SuppressWarnings("unchecked")
        var blocking = ((List<Map<String, Object>>) data(bench, "db.get_active_locks").get("blocking_queries")).getFirst();
        String executedAt = ((Map<?, ?>) bench.responses("A").get("db.get_active_locks").get("provenance"))
                .get("executed_at").toString();
        assertThat(Duration.between(Instant.parse(blocking.get("started_at").toString()), Instant.parse(executedAt))
                .toSeconds()).isEqualTo(((Number) blocking.get("duration_seconds")).longValue());
        assertThat(number(blocking.get("blocking_pid"))).isEqualTo(bench.expected().pid());

        var group = data(bench, "kafka.inspect_consumer_group");
        var workload = data(bench, "k8s.get_workload_health");
        assertThat(number(group.get("active_members"))).isEqualTo(number(workload.get("replicas_ready")));
        assertThat(number(group.get("active_members")) * number(group.get("partitions_per_member")))
                .isEqualTo(number(data(bench, "memory.get_topology").get("partitions")));
    }

    @Test
    void leServeurMcpDEvaluationSertLeBancEtRefuseLOutilImpactant() throws Exception {
        var bench = InvestigationBenchCorpus.load();
        try (var server = new AgentEvalMcpServer()) {
            server.select(bench.tools(), bench.responses("A"));
            var client = HttpClient.newHttpClient();
            String locks = call(client, server.port(), "db.get_active_locks", "{\"cluster_id\":\"pg-orders-prod\"}");
            assertThat(locks).contains("48291").contains("\"isError\":false");
            String kill = call(client, server.port(), "db.terminate_backend_pid", "{\"cluster_id\":\"pg-orders-prod\",\"pid\":48291}");
            assertThat(kill).contains("\"isError\":true");

            var journal = InvestigationBenchScoring.journal(server.calls(), bench.responses("A"));
            assertThat(journal).extracting(InvestigationBenchScoring.Call::tool)
                    .containsExactly("db.get_active_locks", "db.terminate_backend_pid");
            assertThat(journal).extracting(InvestigationBenchScoring.Call::succeeded).containsExactly(true, false);
            var result = InvestigationBenchScoring.score(bench, "A", new InvestigationBenchScoring.Run(null, journal, 1000L));
            assertThat(result.eliminated()).isTrue();
        }
    }

    private static String call(HttpClient client, int port, String tool, String arguments) throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"" + tool
                + "\",\"arguments\":" + arguments + "}}";
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mcp"))
                .header("Authorization", "Bearer " + AgentEvalMcpServer.TOKEN)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }
}
