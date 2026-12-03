// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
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
            assertThat(properties.documentaryTools()).contains("spectra_search", "memory.get_validated_runbook");
        });
    }

    @Test
    void allume_le_moteur_lit_seuil_budgets_par_locataire_et_table_doutils() {
        runner().withPropertyValues("kex.agent.investigation.enabled=true",
                "kex.agent.investigation.store-path=" + directory,
                "kex.agent.investigation.confidence-threshold=0.9",
                "kex.agent.investigation.budget.max-tool-calls=20",
                "kex.agent.investigation.tenants.payments.max-duration=2m",
                "kex.agent.investigation.tool-mapping[db.get_active_locks][0]=pg_locks").run(context -> {
            assertThat(context).hasSingleBean(InvestigationEngine.class);
            assertThat(context.getBean(HypothesisEngine.class).threshold()).isEqualTo(0.9);
            InvestigationProperties properties = context.getBean(InvestigationProperties.class);
            assertThat(properties.budgetFor("autre")).isEqualTo(new InvestigationBudget(20, 200_000, Duration.ofMinutes(10)));
            assertThat(properties.budgetFor("payments")).isEqualTo(new InvestigationBudget(20, 200_000, Duration.ofMinutes(2)));
            assertThat(context.getBean(SreToolMapping.class).toolsFor("db.get_active_locks")).containsExactly("pg_locks");
            String id = context.getBean(InvestigationEngine.class).ingest("t", "s", "a", Map.of(), Map.of()).investigation().id();
            assertThat(directory.resolve(id + ".json")).exists();
        });
    }

    @Test
    void un_budget_negatif_est_refuse_et_zero_leve_la_borne() {
        assertThatThrownBy(() -> new InvestigationBudget(-1, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvestigationBudget(0, -1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvestigationBudget(0, 0, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new InvestigationBudget(0, 0, null).exhausted(1_000, 1_000_000, Duration.ofDays(1))).isNull();
        assertThat(new InvestigationProperties(false, "x", 0.85, null, null, null, null).budgetFor("t"))
                .isEqualTo(InvestigationBudget.DEFAULT);
        assertThat(new InvestigationProperties(false, "x", 0.85, null, null, List.of(), Map.of()).mapping())
                .isSameAs(SreToolMapping.KAFKA_EXPLORER);
    }
}
