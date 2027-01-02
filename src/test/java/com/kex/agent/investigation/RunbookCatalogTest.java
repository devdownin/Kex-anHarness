// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunbookCatalogTest {

    @Test
    void correspondAuxRunbooksKafkaParMotsCles() {
        RunbookCatalog catalog = RunbookCatalog.defaultKafkaCatalog();

        assertThat(catalog.match(Map.of("title", "Consumer lag croissant sur orders-cg")))
                .extracting(InvestigationRunbook::id)
                .containsExactly("RB-KAFKA-CONSUMER-LAG");

        assertThat(catalog.match(Map.of("labels", Map.of("alertname", "KafkaRebalanceStorm"))))
                .extracting(InvestigationRunbook::id)
                .containsExactly("RB-KAFKA-REBALANCE-STORM");

        assertThat(catalog.match(Map.of("summary", "Pic de messages en DLQ", "tags", List.of("kafka"))))
                .extracting(InvestigationRunbook::id)
                .containsExactly("RB-KAFKA-DLQ-SPIKE");

        assertThat(catalog.match(Map.of("title", "Disque plein sur poste bureautique"))).isEmpty();
        assertThat(catalog.match(Map.of())).isEmpty();
        assertThat(RunbookCatalog.empty().match(Map.of("title", "lag"))).isEmpty();
    }

    @Test
    void signaleUnRunbookPerimeDansLeGuidage() {
        RunbookCatalog catalog = RunbookCatalog.defaultKafkaCatalog();

        String fresh = catalog.promptGuidance(Map.of("title", "consumer_lag"), LocalDate.of(2027, 1, 15));
        assertThat(fresh)
                .contains("RB-KAFKA-CONSUMER-LAG")
                .contains("kex_cluster_health")
                .contains("kex_catch_up_estimate")
                .contains("RESTART_CONSUMER / SCALE_CONSUMERS")
                .doesNotContain("runbook périmé");

        String stale = catalog.promptGuidance(Map.of("title", "consumer_lag"), LocalDate.of(2027, 6, 1));
        assertThat(stale)
                .contains("RB-KAFKA-CONSUMER-LAG")
                .contains("ATTENTION : runbook périmé");
    }

    @Test
    void valideLesInvariantsDuRunbook() {
        assertThatThrownBy(() -> new InvestigationRunbook(" ", "Titre", List.of(), List.of(), null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvestigationRunbook("RB-1", " ", List.of(), List.of(), null, null, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InvestigationRunbook.CheckStep(0, "desc", "tool", true))
                .isInstanceOf(IllegalArgumentException.class);

        InvestigationRunbook unreviewed = new InvestigationRunbook("RB-UNREV", "Sans revue",
                List.of("custom"), List.of(), null, null, 0);
        assertThat(unreviewed.maxReviewAgeDays()).isEqualTo(InvestigationRunbook.DEFAULT_MAX_REVIEW_AGE_DAYS);
        assertThat(unreviewed.isStale(LocalDate.of(2027, 1, 2))).isTrue();
    }

    @Test
    void fusionneRunbooksPersonnalisesEtCompteLesPerimes() {
        InvestigationRunbook custom = new InvestigationRunbook("RB-CUSTOM", "Runbook custom",
                List.of("custom_alert"), List.of(), "NOTIFY", LocalDate.of(2026, 1, 1), 30);
        InvestigationRunbook overrideLag = new InvestigationRunbook("RB-KAFKA-CONSUMER-LAG", "Lag personnalisé",
                List.of("lag"), List.of(), "SCALE_CONSUMERS", LocalDate.of(2027, 1, 2), 90);

        RunbookCatalog merged = RunbookCatalog.mergedWithDefaults(List.of(custom, overrideLag));

        assertThat(merged.all()).hasSize(4);
        assertThat(merged.all().stream().filter(rb -> rb.id().equals("RB-KAFKA-CONSUMER-LAG")).findFirst())
                .isPresent().get().extracting(InvestigationRunbook::title).isEqualTo("Lag personnalisé");
        assertThat(merged.staleCount(LocalDate.of(2027, 1, 15))).isEqualTo(1L);
        assertThat(RunbookCatalog.mergedWithDefaults(List.of()).all()).hasSize(3);
    }
}
