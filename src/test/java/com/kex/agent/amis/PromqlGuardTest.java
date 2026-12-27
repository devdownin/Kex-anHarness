// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PromqlGuardTest {

    private final PromqlGuard guard = new PromqlGuard();

    @Test
    void accepte_requetes_valides_et_injecte_enforced_matchers_dans_chaque_selecteur() {
        String raw = "sum by (instance) (rate(http_requests_total{app=\"orders\"}[5m]))"
                + " / sum by (instance) (rate(http_requests_total{app=\"orders\",status=~\"5..\"}[5m]))";
        String safe = guard.parseAndGuard(raw, List.of("tenant=\"acme\"", "env=\"prod\""));

        assertThat(safe).contains("http_requests_total{app=\"orders\",tenant=\"acme\",env=\"prod\"}[5m]");
        assertThat(safe).contains("http_requests_total{app=\"orders\",status=~\"5..\",tenant=\"acme\",env=\"prod\"}[5m]");
    }

    @Test
    void accepte_sous_requetes_et_expressions_enf_vocabulaire_ferme() {
        String heap = "avg(avg_over_time((sum by (instance) (jvm_memory_used_bytes{application=\"pay\",area=\"heap\"})"
                + " / sum by (instance) (jvm_memory_max_bytes{application=\"pay\",area=\"heap\"} > 0))[5m:]))";
        String safe = guard.parseAndGuard(heap, List.of("tenant=\"acme\""));
        assertThat(safe).contains("jvm_memory_used_bytes{application=\"pay\",area=\"heap\",tenant=\"acme\"}");
        assertThat(safe).contains("jvm_memory_max_bytes{application=\"pay\",area=\"heap\",tenant=\"acme\"}");
        assertThat(safe).contains("[5m:]");
    }

    @Test
    void refuse_surcharge_contradictoire_d_un_label_force() {
        assertThatThrownBy(() -> guard.parseAndGuard(
                "up{tenant=\"evil\",app=\"orders\"}", List.of("tenant=\"acme\"")))
                .isInstanceOf(PromqlGuard.PromqlRejectedException.class)
                .hasMessageContaining("Surcharge interdite");

        // En revanche, répéter exactement le matcher forcé est accepté sans doublon.
        String ok = guard.parseAndGuard("up{tenant=\"acme\",app=\"orders\"}", List.of("tenant=\"acme\""));
        assertThat(ok).isEqualTo("up{tenant=\"acme\",app=\"orders\"}");
    }

    @Test
    void refuse_selecteurs_vides_ou_regex_globales_non_ancrees() {
        for (String dangerous : List.of(
                "{}",
                "{__name__=~\".+\"}",
                "{__name__=~\".*\"}",
                "up{job=~\".*\"}",
                "up{job=~\"^.+$\"}",
                "{job!=\"foo\"}")) {
            assertThatThrownBy(() -> guard.parseAndGuard(dangerous, List.of()))
                    .as("Doit refuser : %s", dangerous)
                    .isInstanceOf(PromqlGuard.PromqlRejectedException.class);
        }
    }

    @Test
    void fail_closed_sur_syntaxe_invalide_ou_requete_sans_selecteur() {
        for (String invalid : List.of(
                "",
                "   ",
                "up{app=\"a\"",
                "rate(up[5m)",
                "up[5x]",
                "up; drop table",
                "1 + 2")) {
            assertThatThrownBy(() -> guard.parseAndGuard(invalid, List.of()))
                    .as("Doit refuser fail-closed : %s", invalid)
                    .isInstanceOf(PromqlGuard.PromqlRejectedException.class);
        }
    }

    @Test
    void borne_timeout_max_series_fenetre_et_pas_query_range() {
        PromqlGuard.ValidatedQuery instant = guard.validateInstant(
                "up{job=\"api\"}", List.of(), Duration.ofMinutes(5), 9999);
        assertThat(instant.timeout()).isEqualTo(PromqlGuard.MAX_TIMEOUT);
        assertThat(instant.maxSeries()).isEqualTo(PromqlGuard.DEFAULT_MAX_SERIES);

        Instant end = Instant.parse("2026-12-27T08:00:00Z");
        // > 7 jours refusé
        assertThatThrownBy(() -> guard.validateRange(
                "up{job=\"api\"}", List.of(), end.minus(Duration.ofDays(8)), end,
                Duration.ofHours(1), null, null))
                .isInstanceOf(PromqlGuard.PromqlRejectedException.class)
                .hasMessageContaining("trop large");

        // > 1000 points refusé (24h avec step 10s = 8641 points)
        assertThatThrownBy(() -> guard.validateRange(
                "up{job=\"api\"}", List.of(), end.minus(Duration.ofHours(24)), end,
                Duration.ofSeconds(10), null, null))
                .isInstanceOf(PromqlGuard.PromqlRejectedException.class)
                .hasMessageContaining("Trop de points");

        // Valide : 1h avec step 60s = 61 points
        PromqlGuard.ValidatedRangeQuery valid = guard.validateRange(
                "up{job=\"api\"}", List.of("tenant=\"t1\""), end.minus(Duration.ofHours(1)), end,
                Duration.ofSeconds(60), Duration.ofSeconds(15), 50);
        assertThat(valid.promql()).isEqualTo("up{job=\"api\",tenant=\"t1\"}");
        assertThat(valid.timeout()).isEqualTo(Duration.ofSeconds(15));
        assertThat(valid.maxSeries()).isEqualTo(50);
    }
}
