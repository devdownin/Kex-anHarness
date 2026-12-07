// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.TaskToolPolicy;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.MemoryIdentity;
import com.kex.agent.supervision.RiskLevel;
import com.kex.agent.supervision.StopReason;
import com.kex.agent.testsupport.FlywayTestSchema;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Phase 2a : mémoire épisodique écrite à la seule clôture, masquée, cloisonnée, effaçable ; mémoire procédurale. */
class InvestigationMemoryTest {

    static final String TENANT = "equipe-orders";
    static final Map<String, Object> ALERT = Map.of("alert_name", "KafkaConsumerLagHigh",
            "labels", Map.of("service", "order-processor-service", "topic", "orders-events"),
            "annotations", Map.of("summary", "Consumer lag > 50 000 sur orders-events"));

    @TempDir Path directory;
    InvestigationEngineTest.MutableClock clock;
    InvestigationEngine engine;
    EpisodicMemory memory;
    List<String> runbooks;

    @BeforeEach
    void setUp() {
        clock = new InvestigationEngineTest.MutableClock(Instant.parse("2026-12-03T08:00:00Z"));
        engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory.resolve("inv")),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), clock);
        memory = new EpisodicMemory(new FileIncidentStore(new ObjectMapper(), directory.resolve("inc")), null,
                Duration.ofDays(30), clock);
        runbooks = new ArrayList<>();
        engine.onClosed((investigation, runbook, resolution, actor) -> {
            runbooks.add(runbook);
            memory.capture(investigation, runbook, resolution);
        });
    }

    ToolEnvelope success() {
        return new ToolEnvelope(ToolEnvelope.Status.SUCCESS, new ToolEnvelope.Provenance("src", clock.instant(), 10L,
                RiskLevel.N0, false, List.of()), new ToolEnvelope.Coverage(StopReason.EXHAUSTED), Map.of(), false);
    }

    /** Une investigation menée jusqu'à {@code CONFIRMING}, cause écrite par le modèle telle quelle. */
    String confirming(String tenant, String source, String cause) {
        String id = engine.ingest(tenant, source, "KafkaConsumerLagHigh", Map.of("topic", "orders-events"), ALERT)
                .investigation().id();
        engine.triage(tenant, id);
        engine.hypothesize(tenant, id, List.of(InvestigationEngineTest.open("A", List.of(), List.of()),
                InvestigationEngineTest.open("B", List.of(), List.of())));
        engine.record(tenant, id, "db.get_active_locks", success(), true, 0);
        engine.record(tenant, id, "obs.query_metrics", new ToolEnvelope(ToolEnvelope.Status.SUCCESS,
                new ToolEnvelope.Provenance("prom", clock.instant(), 10L, RiskLevel.N0, false, List.of()),
                new ToolEnvelope.Coverage(StopReason.EXHAUSTED), Map.of(), false), true, 0);
        engine.record(tenant, id, "k8s.get_workload_health", success(), true, 0);
        engine.evaluate(tenant, id, List.of(
                new Hypothesis("A", cause, HypothesisStatus.PROPOSED, null, null, List.of(
                        InvestigationEngineTest.cite("EV-001", "db.get_active_locks"),
                        InvestigationEngineTest.cite("EV-002", "obs.query_metrics")), List.of(), List.of(), List.of()),
                InvestigationEngineTest.open("B", List.of(), List.of(InvestigationEngineTest.cite("EV-003", "k8s.get_workload_health")))));
        assertThat(engine.conclude(tenant, id, null, false).state()).isEqualTo(InvestigationState.CONFIRMING);
        return id;
    }

    @Test
    void une_investigation_confirmee_est_close_et_retenue_masquee_avec_son_runbook() {
        String id = confirming(TENANT, "alertmanager", "PID 48291 (dba@example.com) verrouille orders_audit_log");

        Investigation closed = engine.confirm(TENANT, id, true, "lag résorbé après arrêt du job", "RB-DB-LOCK-01");

        assertThat(closed.state()).isEqualTo(InvestigationState.CLOSED);
        assertThat(memory.list(TENANT)).singleElement().satisfies(incident -> {
            assertThat(incident.incidentId()).isEqualTo(EpisodicMemory.incidentId(id)).startsWith("INC-");
            assertThat(incident.rootCause()).contains("48291", "orders_audit_log").doesNotContain("dba@example.com");
            assertThat(incident.symptoms()).isEqualTo("Consumer lag > 50 000 sur orders-events");
            assertThat(incident.scope()).containsEntry("service", "order-processor-service");
            assertThat(incident.evidenceTools()).containsExactly("db.get_active_locks", "obs.query_metrics");
            assertThat(incident.runbookId()).isEqualTo("RB-DB-LOCK-01");
        });
        // La capture est idempotente : rejouée, elle n'écrit rien de plus.
        assertThat(memory.capture(closed, "RB-DB-LOCK-01", "x")).isNull();
        assertThat(memory.list(TENANT)).hasSize(1);
    }

    @Test
    void ni_une_investigation_infirmee_ni_une_ouverte_nentre_en_memoire() {
        String id = confirming(TENANT, "alertmanager", "cause");

        assertThatThrownBy(() -> engine.confirm(TENANT, id, true, " ", null)).isInstanceOf(IllegalArgumentException.class);
        Investigation refused = engine.confirm(TENANT, id, false, "le lag continue", null);

        assertThat(refused.state()).isEqualTo(InvestigationState.ESCALATED);
        assertThat(memory.capture(refused, null, null)).isNull();
        assertThat(memory.list(TENANT)).isEmpty();
        assertThat(runbooks).isEmpty();
        assertThatThrownBy(() -> engine.confirm(TENANT, id, true, "trop tard", null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ESCALATED");
    }

    @Test
    void une_memoire_indisponible_ne_defait_pas_la_cloture() {
        engine.onClosed((investigation, runbook, resolution, actor) -> { throw new IllegalStateException("disque plein"); });
        String id = confirming(TENANT, "alertmanager", "cause");

        assertThat(engine.confirm(TENANT, id, true, "ok", null).state()).isEqualTo(InvestigationState.CLOSED);
        assertThat(engine.resume(TENANT, id).orElseThrow().state()).isEqualTo(InvestigationState.CLOSED);
    }

    @Test
    void la_recherche_reste_dans_le_locataire_classe_et_dit_pourquoi() {
        engine.confirm(TENANT, confirming(TENANT, "alertmanager", "Verrou sur orders_audit_log tenu par un batch"), true, "ok", null);
        engine.confirm("autre", confirming("autre", "alertmanager", "Verrou sur orders_audit_log"), true, "ok", null);

        var matches = memory.search(TENANT, "KafkaConsumerLagHigh", Map.of("topic", "orders-events", "service", "x"),
                "verrou batch", 5);

        assertThat(matches).singleElement().satisfies(match -> {
            assertThat(match.incident().tenant()).isEqualTo(TENANT);
            assertThat(match.similarity()).isEqualTo(0.8);
            assertThat(match.reasons()).containsExactly("même alerte", "1 label(s) de périmètre en commun", "2 mot(s) en commun");
        });
        assertThat(memory.search(TENANT, "AutreAlerte", Map.of(), "rien de commun", 5)).isEmpty();
    }

    @Test
    void la_retention_cache_puis_purge_et_leffacement_est_immediat() {
        String first = confirming(TENANT, "a", "cause un");
        engine.confirm(TENANT, first, true, "ok", null);
        clock.advance(Duration.ofDays(31));
        assertThat(memory.list(TENANT)).isEmpty();
        assertThat(memory.search(TENANT, "KafkaConsumerLagHigh", Map.of(), null, 5)).isEmpty();

        String second = confirming(TENANT, "b", "cause deux");
        engine.confirm(TENANT, second, true, "ok", null);
        // L'écriture du second a purgé le premier : il n'est plus sur disque, pas seulement caché.
        assertThat(new FileIncidentStore(new ObjectMapper(), directory.resolve("inc")).list(TENANT)).hasSize(1);

        String incident = EpisodicMemory.incidentId(second);
        assertThat(memory.forget("autre", incident)).isFalse();
        assertThat(memory.forget(TENANT, incident)).isTrue();
        assertThat(memory.list(TENANT)).isEmpty();
        assertThat(memory.forget(TENANT, "../etc")).isFalse();
        assertThatThrownBy(() -> new EpisodicMemory(new FileIncidentStore(new ObjectMapper(), directory), null,
                Duration.ZERO, clock)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void le_depot_jdbc_garde_les_memes_regles() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:incidents-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        FlywayTestSchema.migrate(dataSource);
        var store = new JdbcIncidentStore(new JdbcTemplate(dataSource), new ObjectMapper());
        var incident = new IncidentRecord("INC-1", TENANT, "INV-1", clock.instant(), "Lag", Map.of("topic", "t"),
                "symptômes", "cause", List.of("db.get_active_locks"), "RB-1", "ok");

        assertThat(store.save(incident)).isTrue();
        assertThat(store.save(incident)).isFalse();
        assertThat(store.list(TENANT)).containsExactly(incident);
        assertThat(store.list("autre")).isEmpty();
        assertThat(store.delete("autre", "INC-1")).isFalse();
        assertThat(store.purgeBefore(clock.instant())).isZero();
        assertThat(store.purgeBefore(clock.instant().plusSeconds(1))).isEqualTo(1);
        assertThat(store.list(TENANT)).isEmpty();
        store.save(incident);
        assertThat(store.delete(TENANT, "INC-1")).isTrue();
    }

    static LearningEntry skill(String id, String title, String status) {
        return new LearningEntry(id, TENANT, "SKILL", title, "Arrêter la session qui tient le verrou après accord du DBA.",
                null, null, Instant.parse("2026-11-01T00:00:00Z"), status, "dba-lead", Instant.parse("2026-11-02T00:00:00Z"),
                "relu", null, null, List.of(), List.of(), 0, null);
    }

    @Test
    void seul_un_runbook_approuve_est_rendu_par_son_identifiant_ou_ses_mots() {
        var procedural = new ProceduralMemory(owner -> owner.equals(TENANT) ? List.of(
                skill("s1", "RB-DB-LOCK-01 — Verrou PostgreSQL bloquant", "APPROVED"),
                skill("s2", "RB-KAFKA-REBALANCE — Tempête de rééquilibrage", "PENDING"),
                skill("s3", "Purge de cache applicatif", "APPROVED")) : List.of());

        assertThat(procedural.find(TENANT, "rb-db-lock-01", null)).hasValueSatisfying(runbook -> {
            assertThat(runbook.runbookId()).isEqualTo("RB-DB-LOCK-01");
            assertThat(runbook.reviewedBy()).isEqualTo("dba-lead");
        });
        assertThat(procedural.find(TENANT, "RB-KAFKA-REBALANCE", null)).isEmpty();
        assertThat(procedural.find(TENANT, "s3", null)).map(ProceduralMemory.Runbook::runbookId).contains("s3");
        assertThat(procedural.find(TENANT, null, "verrou postgresql")).map(ProceduralMemory.Runbook::runbookId)
                .contains("RB-DB-LOCK-01");
        assertThat(procedural.find(TENANT, null, null)).isEmpty();
        assertThat(procedural.find("autre", "RB-DB-LOCK-01", null)).isEmpty();
    }

    @Test
    void les_outils_lisent_le_locataire_du_contexte_et_se_declarent_documentaires() {
        engine.confirm(TENANT, confirming(TENANT, "alertmanager", "Verrou sur orders_audit_log"), true, "ok", "RB-DB-LOCK-01");
        var tools = new InvestigationMemoryTools(memory, new ProceduralMemory(owner -> List.of(
                skill("s1", "RB-DB-LOCK-01 — Verrou PostgreSQL", "APPROVED"))), new SemanticMemory(null, null), clock);
        var context = new ToolContext(Map.of(MemoryIdentity.OWNER_CONTEXT_KEY, TENANT));

        Map<String, Object> found = tools.searchSimilarIncidents("KafkaConsumerLagHigh", null, "orders-events", null, null, context);
        assertThat(found).containsEntry("status", "SUCCESS");
        assertThat(found.get("provenance").toString()).contains("documentary=true", "source=kex-memory");
        assertThat(found.get("data").toString()).contains("RB-DB-LOCK-01", "orders_audit_log");

        var elsewhere = new ToolContext(Map.of(MemoryIdentity.OWNER_CONTEXT_KEY, "autre"));
        assertThat(tools.searchSimilarIncidents("KafkaConsumerLagHigh", null, null, null, null, elsewhere))
                .containsEntry("status", "NOT_FOUND");
        assertThat(tools.getValidatedRunbook("RB-DB-LOCK-01", null, context)).containsEntry("status", "SUCCESS");
        assertThat(tools.getValidatedRunbook("RB-INCONNU", null, context)).containsEntry("status", "NOT_FOUND");

        var restricted = new ToolContext(Map.of(MemoryIdentity.OWNER_CONTEXT_KEY, TENANT, TaskToolPolicy.ALLOWED_TOOLS,
                Set.of("autre_outil")));
        assertThatThrownBy(() -> tools.getValidatedRunbook("RB-DB-LOCK-01", null, restricted))
                .isInstanceOf(SecurityException.class);
    }
}
