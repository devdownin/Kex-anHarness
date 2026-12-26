// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OperationalBeliefExtractorTest {

    private final Clock clock = Clock.fixed(Instant.parse("2026-09-20T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void extrait_les_triplets_cle_valeur_predicats_et_transitions_en_ignorant_les_titres_de_prose() {
        String text = """
                Note : ceci n'est pas un fait structuré
                Étape 1 : vérifier le cluster
                retention_orders: 7d
                api_auth utilise session_cookies.
                Passer consumer_group_billing vers cg-billing-v2.
                """;

        List<OperationalBeliefExtractor.Triple> triples = OperationalBeliefExtractor.extract(text);

        assertThat(triples).extracting(OperationalBeliefExtractor.Triple::normalizedKey)
                .contains("retention_orders::value", "api_auth::uses", "consumer_group_billing::value")
                .doesNotContain("note::value", "etape_1::value");
    }

    @Test
    void detecte_une_contradiction_entre_un_nouveau_fait_et_un_souvenir_actif() {
        Instant now = clock.instant();
        MemoryEntry active = new MemoryEntry("m-old", "retention_orders: 7 jours", "conv-1", now, null, "alice");

        List<OperationalBeliefExtractor.Conflict> conflicts = OperationalBeliefExtractor.detectConflicts(
                "retention_orders = 30 jours", List.of(active));

        assertThat(conflicts).singleElement().satisfies(conflict -> {
            assertThat(conflict.existingId()).isEqualTo("m-old");
            assertThat(conflict.normalizedKey()).isEqualTo("retention_orders::value");
            assertThat(conflict.previousValue()).isEqualTo("7 jours");
            assertThat(conflict.newValue()).isEqualTo("30 jours");
        });

        assertThat(OperationalBeliefExtractor.detectConflicts("retention_orders: 7 jours.", List.of(active))).isEmpty();
        assertThat(OperationalBeliefExtractor.extract(null)).isEmpty();
        assertThat(OperationalBeliefExtractor.extract("   ")).isEmpty();
    }

    @Test
    void interprete_les_formats_as_of_et_rejette_les_formats_invalides() {
        assertThat(OperationalBeliefExtractor.parseAsOf("2026-09-15T10:00:00Z", clock))
                .isEqualTo(Instant.parse("2026-09-15T10:00:00Z"));
        assertThat(OperationalBeliefExtractor.parseAsOf("2026-09-15", clock))
                .isEqualTo(Instant.parse("2026-09-15T23:59:59Z"));
        assertThat(OperationalBeliefExtractor.parseAsOf("-7d", clock))
                .isEqualTo(clock.instant().minus(Duration.ofDays(7)));
        assertThat(OperationalBeliefExtractor.parseAsOf("-24h", clock))
                .isEqualTo(clock.instant().minus(Duration.ofHours(24)));

        assertThatThrownBy(() -> OperationalBeliefExtractor.parseAsOf("", clock))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OperationalBeliefExtractor.parseAsOf("demain", clock))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reste_lineaire_sur_des_entrees_longues_sans_re_dos() {
        String hostile = "a ".repeat(20_000) + "utilise " + "b ".repeat(20_000);
        long started = System.nanoTime();
        OperationalBeliefExtractor.extract(hostile);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }
}
