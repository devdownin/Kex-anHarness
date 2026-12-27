// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.RiskLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvestigationPropertiesTest {

    @TempDir java.nio.file.Path directory;

    /**
     * Pas de {@code @Configuration} ici : le scan de l'application parcourt aussi les classes de test,
     * et un {@code ObjectMapper} nu déclaré dans un test remplaçait celui de l'application dans
     * {@code HarnessWiringTest}.
     */
    @EnableConfigurationProperties(InvestigationProperties.class)
    static class Base {
    }

    ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withBean(ObjectMapper.class, ObjectMapper::new)
                .withUserConfiguration(Base.class, InvestigationConfiguration.class);
    }

    @Test
    void eteint_par_defaut_rien_nest_construit() {
        runner().run(context -> {
            assertThat(context).doesNotHaveBean(InvestigationEngine.class);
            InvestigationProperties properties = context.getBean(InvestigationProperties.class);
            assertThat(properties.enabled()).isFalse();
            assertThat(properties.budgetFor("x")).isEqualTo(InvestigationBudget.DEFAULT);
            assertThat(properties.mapping().toolsFor("kafka.get_consumer_lag")).contains("kex_consumer_lag");
            assertThat(properties.documentaryTools()).contains(
                    "spectra_search", "spectra_read_document", "memory.get_validated_runbook");
        });
    }

    @Test
    void allume_le_moteur_lit_seuil_budgets_par_locataire_et_table_doutils() {
        runner().withPropertyValues("kex.agent.investigation.enabled=true",
                "kex.agent.investigation.store-path=" + directory,
                "kex.agent.investigation.confidence-threshold=0.9",
                "kex.agent.investigation.budget.max-tool-calls=20",
                "kex.agent.investigation.tenants.payments.max-duration=2m",
                "kex.agent.investigation.tool-mapping[db.get_active_locks][0]=pg_locks",
                "kex.agent.investigation.read-only-tools[0]=dbget_active_locks",
                "kex.agent.investigation.action-risks[db.terminate_session]=N2",
                "kex.agent.investigation.max-rounds=2",
                "kex.agent.investigation.topology.observe=false",
                "kex.agent.investigation.topology.correlation-window=5m",
                "kex.agent.investigation.topology.services.order-processor-service.consumes[0]=orders-events",
                "kex.agent.investigation.topology.services.order-processor-service.depends-on[0]=pg-orders-prod").run(context -> {
            assertThat(context).hasSingleBean(InvestigationEngine.class).hasSingleBean(InvestigationRunner.class);
            assertThat(context.getBean(HypothesisEngine.class).threshold()).isEqualTo(0.9);
            InvestigationProperties properties = context.getBean(InvestigationProperties.class);
            assertThat(properties.budgetFor("autre")).isEqualTo(new InvestigationBudget(20, 200_000, Duration.ofMinutes(10)));
            assertThat(properties.budgetFor("payments")).isEqualTo(new InvestigationBudget(20, 200_000, Duration.ofMinutes(2)));
            assertThat(context.getBean(SreToolMapping.class).toolsFor("db.get_active_locks")).containsExactly("pg_locks");
            assertThat(properties.risks()).containsEntry("dbget_active_locks", RiskLevel.N0)
                    .containsEntry("db.terminate_session", RiskLevel.N2);
            assertThat(properties.maxRounds()).isEqualTo(2);
            assertThat(properties.memory().retention()).isEqualTo(Duration.ofDays(365));
            assertThat(context).hasSingleBean(EpisodicMemory.class).hasSingleBean(ProceduralMemory.class)
                    .hasSingleBean(InvestigationMemoryTools.class).hasSingleBean(IncidentStore.class)
                    .hasSingleBean(SemanticMemory.class);
            assertThat(properties.topology().correlationWindow()).isEqualTo(Duration.ofMinutes(5));
            assertThat(context.getBean(SemanticMemory.class).graph().neighbours("order-processor-service"))
                    .containsExactlyInAnyOrder("orders-events", "pg-orders-prod");
            // La corrélation est branchée : une alerte sur la base rejoint celle du service.
            InvestigationEngine wired = context.getBean(InvestigationEngine.class);
            String first = wired.ingest("t2", "s", "Errors", Map.of("service", "order-processor-service"), Map.of())
                    .investigation().id();
            assertThat(wired.ingest("t2", "s", "Pool", Map.of("database", "pg-orders-prod"), Map.of()).investigation().id())
                    .isEqualTo(first);
            String id = context.getBean(InvestigationEngine.class).ingest("t", "s", "a", Map.of(), Map.of()).investigation().id();
            assertThat(directory.resolve(id + ".json")).exists();
        });
    }

    @Test
    void zero_tour_est_refuse_et_une_action_declaree_garde_son_niveau() {
        assertThatThrownBy(() -> new InvestigationProperties(false, "x", 0.85, null, null, null, null, null, null, 0, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("max-rounds");
        var properties = new InvestigationProperties(false, "x", 0.85, null, null, null, null, List.of("a"),
                Map.of("a", RiskLevel.N2), 1, null, null);
        assertThat(properties.risks()).containsExactly(Map.entry("a", RiskLevel.N2));
        assertThatThrownBy(() -> new InvestigationProperties.Memory(null, Duration.ofDays(-1)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("retention");
        assertThat(new InvestigationProperties.Memory(" ", null).storePath()).isEqualTo(".kex/incidents");
        var topology = new InvestigationProperties.Topology(null, null, null, null, null, null);
        assertThat(topology.connection()).isEqualTo("kafka-explorer");
        assertThat(topology.observe()).isTrue();
        assertThat(topology.correlationKeys()).contains("service", "topic", "consumer_group");
        assertThatThrownBy(() -> new InvestigationProperties.Topology(null, null, null, null, Duration.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void un_budget_negatif_est_refuse_et_zero_leve_la_borne() {
        assertThatThrownBy(() -> new InvestigationBudget(-1, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvestigationBudget(0, -1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvestigationBudget(0, 0, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new InvestigationBudget(0, 0, null).exhausted(1_000, 1_000_000, Duration.ofDays(1))).isNull();
        assertThat(new InvestigationProperties(false, "x", 0.85, null, null, null, null, null, null, 3, null, null).budgetFor("t"))
                .isEqualTo(InvestigationBudget.DEFAULT);
        assertThat(new InvestigationProperties(false, "x", 0.85, null, null, List.of(), Map.of(), null, null, 3, null, null).mapping())
                .isSameAs(SreToolMapping.KAFKA_EXPLORER);
    }
}
