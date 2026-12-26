// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.SkillScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ToolContext;

import static org.assertj.core.api.Assertions.assertThat;

class HybridRecallTest {

    @TempDir
    Path directory;

    @Test
    void route_les_intentions_sre_en_moins_d_une_milliseconde() {
        assertThat(QueryIntentRouter.route("orders.payments.dlq").intent())
                .isEqualTo(QueryIntentRouter.Intent.EXACT_IDENTIFIER);
        assertThat(QueryIntentRouter.route("RB-DB-LOCK-01").intent())
                .isEqualTo(QueryIntentRouter.Intent.EXACT_IDENTIFIER);
        assertThat(QueryIntentRouter.route("comment résoudre un verrou PostgreSQL").intent())
                .isEqualTo(QueryIntentRouter.Intent.HOW_TO_RUNBOOK);
        assertThat(QueryIntentRouter.route("pourquoi avons-nous changé la rétention la semaine dernière").intent())
                .isEqualTo(QueryIntentRouter.Intent.WHY_HISTORY);
        assertThat(QueryIntentRouter.route("alerte KafkaConsumerLagHigh sur le topic orders").intent())
                .isEqualTo(QueryIntentRouter.Intent.INCIDENT_DIAGNOSIS);
        assertThat(QueryIntentRouter.route("vue d'ensemble du cluster").intent())
                .isEqualTo(QueryIntentRouter.Intent.BROAD_RECALL);
        assertThat(QueryIntentRouter.route(" ").intent())
                .isEqualTo(QueryIntentRouter.Intent.BROAD_RECALL);
    }

    @Test
    void fusionne_rrf_propage_sur_les_aretes_et_applique_le_bonus_de_convergence() {
        Map<QueryIntentRouter.Channel, List<HybridRecallFusion.Candidate>> hits = new EnumMap<>(QueryIntentRouter.Channel.class);
        hits.put(QueryIntentRouter.Channel.LEXICAL, List.of(
                new HybridRecallFusion.Candidate("A", 0.9, "lex A"),
                new HybridRecallFusion.Candidate("B", 0.8, "lex B")));
        hits.put(QueryIntentRouter.Channel.TOPOLOGY, List.of(
                new HybridRecallFusion.Candidate("B", 0.9, "topo B"),
                new HybridRecallFusion.Candidate("C", 0.7, "topo C")));

        List<HybridRecallFusion.FusedItem> fused = HybridRecallFusion.fuse(hits,
                QueryIntentRouter.route("alerte lag"),
                List.of(new HybridRecallFusion.Edge("A", "C", 1.0)));

        // B converge sur 2 canaux (bonus +25 %) et passe devant A et C.
        assertThat(fused).extracting(HybridRecallFusion.FusedItem::id).startsWith("B");
        assertThat(fused.getFirst().convergenceBonus()).isEqualTo(0.25);
        assertThat(fused.getFirst().channels()).containsExactlyInAnyOrder(
                QueryIntentRouter.Channel.LEXICAL, QueryIntentRouter.Channel.TOPOLOGY);
        assertThat(HybridRecallFusion.fuse(Map.of(), null, List.of())).isEmpty();
    }

    @Test
    void fait_remonter_un_incident_sur_un_service_voisin_via_topology_graph() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC);
        TopologyGraph graph = new TopologyGraph(Map.of(
                "payments-consumer", new TopologyGraph.Service("team-pay", List.of(), List.of("payments-events"),
                        List.of("cg-payments"), List.of("db-ledger")),
                "unrelated-service", new TopologyGraph.Service("team-other", List.of(), List.of("other-events"),
                        List.of("cg-other"), List.of("db-other"))));

        // BFS 2 sauts depuis payments-events : saut 1 = payments-consumer & cg-payments, saut 2 = db-ledger.
        Map<String, Integer> neighbours = graph.neighbourhood(List.of("payments-events"), 2);
        assertThat(neighbours).containsEntry("payments-consumer", 1)
                .containsEntry("db-ledger", 2)
                .doesNotContainKey("payments-events")
                .doesNotContainKey("db-other");
        assertThat(graph.neighbourhood(List.of(), 2)).isEmpty();

        IncidentStore store = new FileIncidentStore(new ObjectMapper(), directory.resolve("inc"));
        store.save(new IncidentRecord("INC-LEDGER", "alice", "INV-1", clock.instant().minus(Duration.ofDays(2)),
                "PostgresLockContention", Map.of("service", "db-ledger"),
                "Verrou long sur table ledger", "Batch nocturne bloquant db-ledger",
                List.of("db.get_active_locks"), "RB-DB-LOCK-01", "batch arrêté", "bob"));
        store.save(new IncidentRecord("INC-OTHER", "alice", "INV-2", clock.instant().minus(Duration.ofDays(1)),
                "DiskFull", Map.of("service", "db-other"),
                "Disque saturé", "Logs non purgés", List.of("k8s.events"), null, "nettoyé", "bob"));

        var episodic = new EpisodicMemory(store, null, Duration.ofDays(30), clock);
        var procedural = new ProceduralMemory(owner -> List.of());
        var tools = new InvestigationMemoryTools(episodic, procedural, new SemanticMemory(graph, null), clock);

        // Recherche sur le topic payments-events : remonte INC-LEDGER à 2 sauts topologiques, pas INC-OTHER !
        List<EpisodicMemory.Match> matches = episodic.searchHybrid("alice", "KafkaConsumerLagHigh",
                Map.of("topic", "payments-events"), "lag consommateur bloqué", graph, 5);
        assertThat(matches).singleElement().satisfies(match -> {
            assertThat(match.incident().incidentId()).isEqualTo("INC-LEDGER");
            assertThat(match.reasons()).anyMatch(r -> r.contains("voisin topologique (2 saut(s)) : db-ledger"));
            assertThat(match.reasons()).anyMatch(r -> r.contains("runbook validé : RB-DB-LOCK-01"));
        });

        Map<String, Object> toolResult = tools.searchSimilarIncidents("KafkaConsumerLagHigh", null, "payments-events",
                null, "lag bloqué", new ToolContext(Map.of("kex.owner", "alice")));
        assertThat(toolResult.get("status")).isEqualTo("SUCCESS");
    }

    @Test
    void classe_les_runbooks_approuves_par_declencheurs_et_recouvrement_lexical() {
        Instant now = Instant.parse("2026-12-10T10:00:00Z");
        LearningEntry lockRb = new LearningEntry("s-lock", "alice", "SKILL",
                "RB-DB-LOCK-01 — Verrou base de données", "Vérifier pg_stat_activity avant action.",
                "ok", null, now, "APPROVED", "admin", now, "ok", null,
                SkillScope.DOMAIN, List.of("consumer lag", "deadlock"), List.of(), 0, null);
        LearningEntry diskRb = new LearningEntry("s-disk", "alice", "SKILL",
                "RB-DISK-01 — Disque broker saturé", "Vérifier la rétention et le lag.",
                "ok", null, now, "APPROVED", "admin", now, "ok", null,
                SkillScope.DOMAIN, List.of("disk full"), List.of(), 0, null);

        var procedural = new ProceduralMemory(owner -> List.of(lockRb, diskRb));

        // Le déclencheur "consumer lag" fait converger s-lock sur le canal PROCEDURAL.
        List<ProceduralMemory.RunbookMatch> matches = procedural.search("alice", null,
                "comment diagnostiquer un consumer lag avec verrou", 5);
        assertThat(matches).isNotEmpty();
        assertThat(matches.getFirst().runbook().runbookId()).isEqualTo("RB-DB-LOCK-01");
        assertThat(matches.getFirst().reasons()).anyMatch(r -> r.contains("déclencheur"));
        assertThat(procedural.find("alice", "RB-DISK-01", null)).isPresent();
    }
}
