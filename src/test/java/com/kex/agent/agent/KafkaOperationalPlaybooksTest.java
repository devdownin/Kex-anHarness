// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KafkaOperationalPlaybooksTest {
    @Test
    void routes_combined_incident_to_relevant_evidence_without_reprocessing() {
        String procedure = KafkaOperationalPlaybooks.forRequest(
                "Pourquoi le lag augmente et la DLQ se remplit ?");
        assertThat(procedure).contains("kex_consumer_lag_trend", "kex_dlq_review",
                "topic source explicite", "Ne pas retraiter automatiquement");
        assertThat(procedure).doesNotContain("kex_topic_configuration");
    }

    @Test
    void prevision_requires_quality_and_never_becomes_an_incident_on_its_own() {
        assertThat(KafkaOperationalPlaybooks.forRequest("Anticiper le lag avec TimesFM"))
                .contains("kex_list_forecastable_metrics", "kex_metric_history", "kex_get_forecast_quality",
                        "kex_forecast_metric", "kex_list_predicted_threshold_breaches", "SHADOW", "STALE",
                        "pas une probabilité calibrée", "Ne pas activer, alerter ou corriger",
                        "Constat actuel, Prévision", "Vérifications proposées", "Ne pas inventer les topics");
    }

    @Test
    void unrelated_question_does_not_receive_kafka_procedure() {
        assertThat(KafkaOperationalPlaybooks.forRequest("Quel est mon calendrier demain ?")).isEmpty();
    }

    @Test
    void policy_review_requires_an_environment_and_distinguishes_declared_dlq_links() {
        String procedure = KafkaOperationalPlaybooks.forRequest("Audit de configuration des topics et de la DLQ");
        assertThat(procedure).contains("kex_topic_policy_review", "nom", "NOT_CONFIGURED",
                "kex_dlq_review", "déclarative", "Ne pas retraiter automatiquement");
    }

    @Test
    void linear_matching_handles_dead_letter_and_long_repetitions_without_backtracking() {
        assertThat(KafkaOperationalPlaybooks.forRequest("Inspecter la dead-letter queue et consommateur en retard"))
                .contains("kex_dlq_review", "kex_consumer_lag_trend");
        assertThat(KafkaOperationalPlaybooks.forRequest("dead\nletter isolée")).isEmpty();
        assertThat(KafkaOperationalPlaybooks.forRequest("audit ".repeat(5000))).isEmpty();
        assertThat(KafkaOperationalPlaybooks.forRequest("retard ".repeat(5000))).isEmpty();
        assertThat(KafkaOperationalPlaybooks.forRequest("lettre ".repeat(5000))).isEmpty();
    }

    @Test
    void rejouer_une_dlq_passe_par_la_capacite_simulee_jamais_par_l_outil_direct() {
        String procedure = KafkaOperationalPlaybooks.forRequest("Peut-on rejouer la DLQ orders.dlq ?");
        assertThat(procedure).contains("ne jamais appeler kex_dlq_replay", "REPLAY_MESSAGES", "dryRun",
                "planDigest", "kex_dlq_diagnosis", "kex_consumer_progress");
    }

    @Test
    void un_retard_face_a_une_echeance_s_estime_et_se_compte_en_objets_metier() {
        String procedure = KafkaOperationalPlaybooks.forRequest(
                "Le retard sera-t-il rattrapé avant l'échéance de 10 h, et combien de commandes attendent ?");
        assertThat(procedure).contains("kex_catch_up_estimate", "NOT_ESTIMABLE", "kex_pending_business_keys",
                "moins N", "keyField", "pas une promesse");
    }

    @Test
    void plusieurs_processus_degrades_font_d_abord_ecarter_le_cluster_puis_lire_les_changements() {
        String procedure = KafkaOperationalPlaybooks.forRequest(
                "Plusieurs processus sont en retard : cause commune ? Qu'est-ce qui a changé ?");
        assertThat(procedure).contains("kex_cluster_health", "UNKNOWN n'est pas HEALTHY", "kex_recent_changes",
                "observedSince", "corrélation");
    }

    @Test
    void la_reprise_apres_un_redemarrage_se_mesure_sans_lire_l_absence_comme_un_echec() {
        String procedure = KafkaOperationalPlaybooks.forRequest("Le consumer a-t-il repris la consommation après le redémarrage ?");
        assertThat(procedure).contains("kex_consumer_progress", "non mesuré", "idle");
    }
}
