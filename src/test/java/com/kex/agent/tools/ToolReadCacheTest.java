// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ToolReadCacheTest {

    /** Une horloge qu'on avance à la main : l'âge et l'expiration se vérifient sans attendre. */
    private static final class Ticking extends Clock {
        private Instant now = Instant.parse("2026-12-01T09:00:00Z");
        void advance(Duration step) { now = now.plus(step); }
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final Ticking clock = new Ticking();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private ToolReadCache cache(Map<String, Duration> ttl) {
        return cache(ttl, 1000);
    }

    private ToolReadCache cache(Map<String, Duration> ttl, int maxEntries) {
        return new ToolReadCache(new ToolReadCacheProperties(true, maxEntries, 1000, Set.of("DIAGNOSTIC", "TRIAGE"), ttl),
                clock, meters, tool -> tool.startsWith("kafka_explorer__") ? Optional.of("kafka-explorer") : Optional.empty());
    }

    private double count(String tool, String outcome) {
        return meters.counter("kex.agent.tool.read_cache", "tool", tool, "outcome", outcome).count();
    }

    private static final String TOPICS = "kafka_explorer__kex_list_topics";

    @Test
    void sert_une_lecture_declaree_avec_son_age_puis_l_oublie_a_expiration() {
        ToolReadCache cache = cache(Map.of("kex_list_topics", Duration.ofSeconds(60)));
        assertThat(cache.lookup(TOPICS, "{}", Map.of())).isEmpty();
        cache.store(TOPICS, "{}", Map.of(), "orders, payments");

        clock.advance(Duration.ofSeconds(12));
        assertThat(cache.lookup(TOPICS, "{}", Map.of())).hasValueSatisfying(hit -> {
            assertThat(hit.result()).isEqualTo("orders, payments");
            assertThat(hit.age()).isEqualTo(Duration.ofSeconds(12));
        });

        clock.advance(Duration.ofSeconds(48));
        assertThat(cache.lookup(TOPICS, "{}", Map.of())).as("expiré à 60 s pile").isEmpty();
        assertThat(count(TOPICS, "miss")).isEqualTo(2.0);
        assertThat(count(TOPICS, "hit")).isEqualTo(1.0);
    }

    @Test
    void l_ordre_des_champs_ne_change_pas_la_cle_mais_une_valeur_differente_oui() {
        // Un espace ou une casse peuvent nommer un autre topic : la clé ne normalise que l'ordre.
        ToolReadCache cache = cache(Map.of("kex_topic_configuration", Duration.ofMinutes(5)));
        String tool = "kafka_explorer__kex_topic_configuration";
        cache.store(tool, "{\"topic\":\"orders\",\"verbose\":true}", Map.of(), "retention 7d");
        assertThat(cache.lookup(tool, "{ \"verbose\" : true, \"topic\" : \"orders\" }", Map.of())).isPresent();
        assertThat(cache.lookup(tool, "{\"topic\":\"Orders\",\"verbose\":true}", Map.of())).isEmpty();
        assertThat(cache.lookup(tool, "{\"topic\":\"orders \",\"verbose\":true}", Map.of())).isEmpty();
        assertThat(cache.lookup(tool, "pas du json", Map.of())).isEmpty();
    }

    @Test
    void la_supervision_et_un_appel_marque_lisent_toujours_la_source() {
        ToolReadCache cache = cache(Map.of("kex_list_topics", Duration.ofSeconds(60)));
        cache.store(TOPICS, "{}", Map.of(), "orders");
        assertThat(cache.lookup(TOPICS, "{}", Map.of("kex.model-task", "DIAGNOSTIC"))).isEmpty();
        assertThat(cache.lookup(TOPICS, "{}", Map.of("kex.model-task", "triage"))).isEmpty();
        assertThat(cache.lookup(TOPICS, "{}", Map.of(ToolReadCache.BYPASS, true))).isEmpty();
        assertThat(cache.lookup(TOPICS, "{}", Map.of("kex.model-task", "CHAT"))).isPresent();
        assertThat(count(TOPICS, "bypass")).isEqualTo(3.0);

        // Ce que lit la supervision n'est pas non plus gardé pour les autres.
        cache.clear();
        cache.store(TOPICS, "{}", Map.of("kex.model-task", "DIAGNOSTIC"), "orders");
        assertThat(cache.size()).isZero();
    }

    @Test
    void un_outil_absent_de_la_table_vide_sa_connexion_mais_pas_une_lecture_declaree_a_zero() {
        ToolReadCache cache = cache(Map.of("kex_list_topics", Duration.ofSeconds(60), "kex_sql_query", Duration.ZERO));
        cache.store(TOPICS, "{}", Map.of(), "orders");
        cache.store("other__kex_list_topics", "{}", Map.of(), "elsewhere");

        cache.store("kafka_explorer__kex_sql_query", "{\"sql\":\"SELECT 1\"}", Map.of(), "1");
        assertThat(cache.lookup("kafka_explorer__kex_sql_query", "{\"sql\":\"SELECT 1\"}", Map.of()))
                .as("0s : jamais gardé").isEmpty();
        assertThat(cache.lookup(TOPICS, "{}", Map.of())).as("une lecture déclarée ne vide rien").isPresent();

        cache.store("kafka_explorer__kex_create_topic", "{\"topic\":\"new\"}", Map.of(), "created");
        assertThat(cache.lookup(TOPICS, "{}", Map.of())).as("un outil inconnu a pu écrire").isEmpty();
        assertThat(cache.lookup("other__kex_list_topics", "{}", Map.of())).as("les autres connexions restent").isPresent();
    }

    @Test
    void borne_le_nombre_d_entrees_et_la_taille_d_un_resultat() {
        ToolReadCache cache = cache(Map.of("kex_topic_configuration", Duration.ofMinutes(5)), 2);
        String tool = "kafka_explorer__kex_topic_configuration";
        cache.store(tool, "{\"topic\":\"a\"}", Map.of(), "a");
        cache.store(tool, "{\"topic\":\"b\"}", Map.of(), "b");
        cache.store(tool, "{\"topic\":\"c\"}", Map.of(), "c");
        assertThat(cache.size()).isEqualTo(2);
        assertThat(cache.lookup(tool, "{\"topic\":\"a\"}", Map.of())).as("la plus ancienne part").isEmpty();

        cache.store(tool, "{\"topic\":\"big\"}", Map.of(), "x".repeat(1001));
        assertThat(cache.lookup(tool, "{\"topic\":\"big\"}", Map.of())).isEmpty();
    }

    @Test
    void eteint_il_ne_garde_ni_ne_compte_rien() {
        ToolReadCache cache = ToolReadCache.disabled();
        cache.store(TOPICS, "{}", Map.of(), "orders");
        assertThat(cache.lookup(TOPICS, "{}", Map.of())).isEmpty();
        assertThat(cache.size()).isZero();
    }

    @Test
    void un_message_qui_demande_l_etat_present_est_reconnu_en_francais_comme_en_anglais() {
        for (String fresh : List.of("Je viens de créer le topic refunds à l'instant. Le vois-tu ?",
                "Et maintenant, où en est le retard ?", "Relance le comptage, s'il te plaît",
                "Relis la configuration", "Le topic est-il à jour ?", "Je viens d’ajouter une partition",
                "I just created it, do you see it now?", "Check the lag again", "Refresh the topic list")) {
            assertThat(ToolReadCache.asksForFreshData(fresh)).as(fresh).isTrue();
        }
        for (String stable : List.of("Quels topics y a-t-il sur le cluster ?", "Combien de partitions a orders ?",
                "Donne-moi la liste complète des topics.", "Adjust the retention", "Do you know the lag?",
                "La relation entre orders et payments", "", "   ")) {
            assertThat(ToolReadCache.asksForFreshData(stable)).as(stable).isFalse();
        }
        assertThat(ToolReadCache.asksForFreshData(null)).isFalse();
    }

    @Test
    void un_tour_qui_demande_l_etat_present_relit_la_source_et_rafraichit_le_cache() {
        ToolReadCache cache = cache(Map.of("kex_list_topics", Duration.ofSeconds(60)));
        cache.store(TOPICS, "{}", Map.of(), "orders, payments");
        clock.advance(Duration.ofSeconds(10));

        // Le tour « je viens de créer refunds » ne reçoit pas la liste d'avant…
        assertThat(cache.lookup(TOPICS, "{}", Map.of(ToolReadCache.REFRESH, true))).isEmpty();
        assertThat(count(TOPICS, "refresh")).isEqualTo(1.0);
        // …et ce qu'il relit remplace l'entrée, que le tour suivant reçoit.
        cache.store(TOPICS, "{}", Map.of(ToolReadCache.REFRESH, true), "orders, payments, refunds");
        assertThat(cache.lookup(TOPICS, "{}", Map.of())).hasValueSatisfying(hit ->
                assertThat(hit.result()).isEqualTo("orders, payments, refunds"));
    }

    @Test
    void les_outils_onto_et_arch_diff_sont_caches_selon_leur_ttl_et_invalides_par_record_ontology_arbitrations() {
        ToolReadCache cache = new ToolReadCache(
                new ToolReadCacheProperties(true, 1000, 200_000, Set.of("DIAGNOSTIC", "TRIAGE"), Map.of(
                        "align_polyglot_concepts", Duration.ofMinutes(5),
                        "get_ontology_arbitration_brief", Duration.ofMinutes(2),
                        "diff_architecture_runs", Duration.ofMinutes(5))),
                clock, meters,
                tool -> tool.startsWith("myarchitec__") ? Optional.of("myarchitec") : Optional.empty());

        cache.store("myarchitec__align_polyglot_concepts", "{\"sources\":[\"/a\"]}", Map.of(), "{\"concepts\":[]}");
        cache.store("myarchitec__get_ontology_arbitration_brief", "{\"landscape_path\":\"/l.json\"}", Map.of(), "{\"pairs\":[]}");
        cache.store("myarchitec__diff_architecture_runs", "{\"baseline_dir\":\"/b\",\"current_dir\":\"/c\"}", Map.of(), "{\"summary\":{}}");

        clock.advance(Duration.ofMinutes(3));
        assertThat(cache.lookup("myarchitec__get_ontology_arbitration_brief", "{\"landscape_path\":\"/l.json\"}", Map.of()))
                .as("brief expiré après 2 min").isEmpty();
        assertThat(cache.lookup("myarchitec__align_polyglot_concepts", "{\"sources\":[\"/a\"]}", Map.of())).isPresent();
        assertThat(cache.lookup("myarchitec__diff_architecture_runs", "{\"baseline_dir\":\"/b\",\"current_dir\":\"/c\"}", Map.of())).isPresent();

        // record_ontology_arbitrations est hors table TTL : son appel invalide la connexion myarchitec.
        cache.store("myarchitec__record_ontology_arbitrations", "{\"landscape_path\":\"/l.json\"}", Map.of(), "{\"recorded_count\":1}");
        assertThat(cache.lookup("myarchitec__align_polyglot_concepts", "{\"sources\":[\"/a\"]}", Map.of())).isEmpty();
        assertThat(cache.lookup("myarchitec__diff_architecture_runs", "{\"baseline_dir\":\"/b\",\"current_dir\":\"/c\"}", Map.of())).isEmpty();
    }
}
