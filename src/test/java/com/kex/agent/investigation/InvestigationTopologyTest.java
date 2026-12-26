// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.memory.MemoryIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ToolContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Phase 2b : topologie déclarée et observée, corrélation topologique et temporelle d'alertes (ADR-08). */
class InvestigationTopologyTest {

    static final String TENANT = "equipe-orders";

    /** La topologie de l'annexe A.4 : passerelle → orders-events → order-processor → PostgreSQL et Redis. */
    static final TopologyGraph GRAPH = new TopologyGraph(Map.of(
            "order-api-gateway", new TopologyGraph.Service("team-api", List.of("orders-events"), null, null, null),
            "order-processor-service", new TopologyGraph.Service("team-orders", null, List.of("orders-events"),
                    List.of("cg-order-processor"), List.of("pg-orders-prod", "redis-orders-cache")),
            "batch-archiver-job", new TopologyGraph.Service("team-data", null, null, null, List.of("pg-orders-prod"))));

    @TempDir Path directory;
    InvestigationEngineTest.MutableClock clock;
    InvestigationEngine engine;

    @BeforeEach
    void setUp() {
        clock = new InvestigationEngineTest.MutableClock(Instant.parse("2026-12-03T08:00:00Z"));
        engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), clock);
        engine.correlator(new AlertCorrelator(GRAPH, Duration.ofMinutes(15), null));
    }

    @Test
    void le_graphe_dit_les_voisins_directs_et_ce_qui_relie_deux_perimetres() {
        assertThat(GRAPH.neighbours("order-processor-service"))
                .containsExactlyInAnyOrder("orders-events", "cg-order-processor", "pg-orders-prod", "redis-orders-cache");
        assertThat(GRAPH.neighbours("inconnu")).isEmpty();
        assertThat(GRAPH.relation(List.of("orders-events"), List.of("orders-events"))).isEqualTo("périmètre commun : orders-events");
        assertThat(GRAPH.relation(List.of("pg-orders-prod"), List.of("order-processor-service")))
                .isEqualTo("voisins directs : pg-orders-prod — order-processor-service");
        // Deux voisins d'un même nœud ne sont pas voisins entre eux : la corrélation s'arrête au premier pas.
        assertThat(GRAPH.relation(List.of("order-api-gateway"), List.of("pg-orders-prod"))).isNull();
        assertThat(GRAPH.serviceOfGroup("cg-order-processor")).isEqualTo("order-processor-service");
        assertThat(GRAPH.topic("orders-events")).satisfies(view -> {
            assertThat(view.producers()).containsExactly("order-api-gateway");
            assertThat(view.consumers()).singleElement().satisfies(consumer -> {
                assertThat(consumer.consumerGroup()).isEqualTo("cg-order-processor");
                assertThat(consumer.downstreamDependencies()).containsExactly("pg-orders-prod", "redis-orders-cache");
            });
        });
        assertThat(TopologyGraph.EMPTY.isEmpty()).isTrue();
    }

    @Test
    void la_vue_dun_topic_dit_ce_qui_est_declare_observe_ou_les_deux() {
        var memory = new SemanticMemory(GRAPH, topic -> new TopologyObserver.Observed(12,
                new java.util.LinkedHashMap<>(Map.of("cg-order-processor", "BEHIND", "cg-audit", "STALLED")), List.of()));

        Map<String, Object> view = memory.topic("orders-events");

        assertThat(view).containsEntry("partitions", 12);
        assertThat(view.get("producers").toString()).contains("order-api-gateway", "declared");
        List<?> consumers = (List<?>) view.get("consumers");
        assertThat(consumers).hasSize(2);
        assertThat(consumers.get(0).toString()).contains("cg-order-processor", "declared+observed", "BEHIND", "pg-orders-prod");
        assertThat(consumers.get(1).toString()).contains("cg-audit", "origin=observed", "STALLED");
        assertThat(view.get("not_observed").toString()).contains("rétention");

        var blind = new SemanticMemory(GRAPH, null).topic("orders-events");
        assertThat(blind).containsEntry("partitions", null);
        assertThat(blind.get("not_observed").toString()).contains("observation désactivée");
        assertThat(new SemanticMemory(null, null).topic("x").get("not_observed").toString()).contains("aucun déclaré");
        assertThat(memory.service("order-processor-service")).containsEntry("owner", "team-orders");
        assertThat(memory.service("inconnu")).isNull();
    }

    @Test
    void lobservation_passe_par_le_catalogue_en_lecture_seule_et_nomme_ce_qui_manque() {
        McpToolCatalog catalog = mock(McpToolCatalog.class);
        when(catalog.isReadOnly("kafka-explorer", "kex_describe_topic")).thenReturn(true);
        when(catalog.isReadOnly("kafka-explorer", "kex_consumer_lag")).thenReturn(true);
        when(catalog.call(eq("kafka-explorer"), eq("kex_describe_topic"), anyMap())).thenReturn(new McpToolResult(
                "kafka-explorer", "kex_describe_topic", false, List.of(),
                Map.of("data", Map.of("partitions", 12, "consumerGroups", List.of("cg-order-processor")))));
        when(catalog.call(eq("kafka-explorer"), eq("kex_consumer_lag"), anyMap())).thenReturn(new McpToolResult(
                "kafka-explorer", "kex_consumer_lag", false,
                List.of("pas du json", "{\"data\":{\"groups\":[{\"groupId\":\"cg-order-processor\",\"verdict\":\"STALLED\"}]}}"),
                null));

        var observed = new McpTopologyObserver(catalog, "kafka-explorer").observe("orders-events");

        assertThat(observed.partitions()).isEqualTo(12);
        assertThat(observed.consumerGroups()).containsExactly(Map.entry("cg-order-processor", "STALLED"));
        assertThat(observed.notObserved()).isEmpty();

        McpToolCatalog refusing = mock(McpToolCatalog.class);
        when(refusing.isReadOnly(any(), eq("kex_describe_topic"))).thenReturn(false);
        when(refusing.isReadOnly(any(), eq("kex_consumer_lag"))).thenReturn(true);
        when(refusing.call(any(), eq("kex_consumer_lag"), anyMap())).thenThrow(new IllegalStateException("coupé"));
        var partial = new McpTopologyObserver(refusing, "kx").observe("t");
        assertThat(partial.partitions()).isNull();
        assertThat(partial.notObserved()).containsExactly("kex_describe_topic : non autorisé en lecture seule sur kx",
                "kex_consumer_lag : IllegalStateException");
        verify(refusing, never()).call(any(), eq("kex_describe_topic"), anyMap());

        McpToolCatalog failing = mock(McpToolCatalog.class);
        when(failing.isReadOnly(any(), any())).thenReturn(true);
        when(failing.call(any(), eq("kex_describe_topic"), anyMap()))
                .thenReturn(new McpToolResult("k", "kex_describe_topic", true, List.of(), null));
        when(failing.call(any(), eq("kex_consumer_lag"), anyMap()))
                .thenReturn(new McpToolResult("k", "kex_consumer_lag", false, List.of("{}"), null));
        assertThat(new McpTopologyObserver(failing, "k").observe("t").notObserved())
                .containsExactly("kex_describe_topic : en erreur", "kex_consumer_lag : réponse sans données");
    }

    String open(String source, String alert, Map<String, String> scope) {
        return engine.ingest(TENANT, source, alert, scope, Map.of()).investigation().id();
    }

    @Test
    void une_alerte_du_meme_topic_devient_un_signal_mais_deux_pas_ne_font_pas_des_voisins() {
        String lag = open("alertmanager", "KafkaConsumerLagHigh", Map.of("topic", "orders-events",
                "consumer_group", "cg-order-processor", "env", "prod"));
        clock.advance(Duration.ofMinutes(4));

        var throughput = engine.ingest(TENANT, "prometheus", "TopicThroughputDrop", Map.of("topic", "orders-events"), Map.of());
        // La base est à deux pas du groupe (groupe → service → base) : ce n'est pas un voisin direct.
        var pool = engine.ingest(TENANT, "prometheus", "PgPoolExhausted", Map.of("database", "pg-orders-prod", "env", "prod"),
                Map.of());

        assertThat(throughput.duplicate()).isFalse();
        assertThat(throughput.attached()).isTrue();
        assertThat(throughput.investigation().id()).isEqualTo(lag);
        assertThat(throughput.correlated()).isEqualTo("périmètre commun : orders-events");
        assertThat(pool.attached()).isFalse();
        assertThat(pool.investigation().id()).isNotEqualTo(lag);
    }

    @Test
    void la_fin_d_une_alerte_n_annule_pas_celles_qui_s_y_sont_rattachees() {
        Map<String, String> scope = Map.of("service", "billing", "nfr", "A");
        String id = open("argos", "A", scope);
        assertThat(engine.ingest(TENANT, "argos", "B", Map.of("service", "billing", "nfr", "B"), Map.of()).correlated()).isNotNull();

        assertThat(engine.resolved(TENANT, "argos", "A", scope, "fin")).map(Investigation::id).contains(id);
        assertThat(engine.resume(TENANT, id).orElseThrow().state()).isEqualTo(InvestigationState.INGESTED);
    }

    @Test
    void un_signal_renvoye_est_un_doublon() {
        String id = open("argos", "A", Map.of("service", "billing", "nfr", "A"));
        Map<String, String> other = Map.of("service", "billing", "nfr", "B");
        assertThat(engine.ingest(TENANT, "argos", "B", other, Map.of()).duplicate()).isFalse();
        assertThat(engine.ingest(TENANT, "argos", "B", other, Map.of()).duplicate()).isTrue();
        assertThat(engine.resume(TENANT, id).orElseThrow().signals()).hasSize(1);
    }

    @Test
    void le_rattachement_suit_les_voisins_directs_et_ignore_les_labels_denvironnement() {
        String processor = open("alertmanager", "ProcessorErrors", Map.of("service", "order-processor-service", "env", "prod"));
        clock.advance(Duration.ofMinutes(4));

        var pool = engine.ingest(TENANT, "prometheus", "PgPoolExhausted", Map.of("database", "pg-orders-prod", "env", "prod"),
                Map.of("severity", "critical"));
        var other = engine.ingest(TENANT, "prometheus", "DiskFull", Map.of("service", "billing", "env", "prod"), Map.of());

        assertThat(pool.investigation().id()).isEqualTo(processor);
        assertThat(pool.correlated()).isEqualTo("voisins directs : pg-orders-prod — order-processor-service");
        Investigation target = engine.resume(TENANT, processor).orElseThrow();
        assertThat(target.signals()).singleElement().satisfies(signal -> {
            assertThat(signal.alertName()).isEqualTo("PgPoolExhausted");
            assertThat(signal.scope()).containsEntry("database", "pg-orders-prod");
            assertThat(signal.receivedAt()).isEqualTo(clock.instant());
        });
        assertThat(other.attached()).isFalse();
        assertThat(other.investigation().id()).isNotEqualTo(processor);
    }

    @Test
    void hors_fenetre_ou_apres_diagnostic_une_alerte_ouvre_sa_propre_investigation() {
        String first = open("alertmanager", "ProcessorErrors", Map.of("service", "order-processor-service"));
        clock.advance(Duration.ofMinutes(16));
        var late = engine.ingest(TENANT, "prometheus", "PgPoolExhausted", Map.of("database", "pg-orders-prod"), Map.of());
        assertThat(late.attached()).isFalse();

        // Une même alerte reste un doublon (clé de déduplication), avant toute corrélation.
        var again = engine.ingest(TENANT, "alertmanager", "ProcessorErrors", Map.of("service", "order-processor-service"), Map.of());
        assertThat(again.duplicate()).isTrue();
        assertThat(again.investigation().id()).isEqualTo(first);

        var correlator = new AlertCorrelator(GRAPH, Duration.ofMinutes(15), Set.of("service"));
        var diagnosed = new Investigation("INV-D", TENANT, "k", InvestigationState.DIAGNOSED,
                Map.of("scope", Map.of("service", "order-processor-service")), InvestigationBudget.DEFAULT, clock.instant(),
                null, null, 0, 0, List.of(), List.of(), List.of(), "HYP-01", 0);
        assertThat(correlator.correlate(Map.of("service", "order-processor-service"), clock.instant(), List.of(diagnosed)))
                .isEmpty();
        assertThat(correlator.correlate(Map.of("env", "prod"), clock.instant(), List.of(diagnosed))).isEmpty();
        assertThatThrownBy(() -> new AlertCorrelator(GRAPH, Duration.ZERO, null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(correlator.window()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void sans_topologie_seul_un_noeud_commun_rapproche() {
        var correlator = new AlertCorrelator(null, Duration.ofMinutes(15), null);
        var open = new Investigation("INV-O", TENANT, "k", InvestigationState.INGESTED,
                Map.of("scope", Map.of("topic", "orders-events")), InvestigationBudget.DEFAULT, clock.instant(),
                null, null, 0, 0, List.of(), List.of(), List.of(), null, 0);
        assertThat(correlator.correlate(Map.of("topic", "orders-events"), clock.instant(), List.of(open)))
                .map(AlertCorrelator.Match::reason).contains("périmètre commun : orders-events");
        assertThat(correlator.correlate(Map.of("service", "order-processor-service"), clock.instant(), List.of(open)))
                .isEmpty();
    }

    @Test
    void loutil_de_topologie_nest_pas_documentaire() {
        var tools = new InvestigationMemoryTools(null, null, new SemanticMemory(GRAPH, null), clock);
        var context = new ToolContext(Map.of(MemoryIdentity.OWNER_CONTEXT_KEY, TENANT));

        Map<String, Object> view = tools.getTopology("kafka-prod-eu1", "orders-events", "order-processor-service", context);

        assertThat(view).containsEntry("status", "SUCCESS").doesNotContainKey("note");
        assertThat(view.get("provenance").toString()).contains("documentary=false", "kex-semantic-memory");
        assertThat(view.get("data").toString()).contains("cg-order-processor", "pg-orders-prod", "kafka-prod-eu1", "team-orders");
        assertThat(tools.getTopology(null, null, null, context)).containsEntry("status", "NOT_FOUND");
        assertThat(tools.getTopology(null, null, "inconnu", context).get("data").toString()).contains("non déclaré");
    }
}
