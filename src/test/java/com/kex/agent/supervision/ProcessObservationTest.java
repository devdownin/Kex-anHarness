// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProcessObservationTest {

    @Test
    void un_hint_de_la_forme_documentee_donne_topics_groupes_et_cle_metier() {
        ProcessObservation observed = ProcessObservation.fromHint(
                "topics [integration.received, integration.validated], consumer group integration-consumer, "
                        + "business key $.orderId");

        assertThat(observed.topics()).containsExactly("integration.received", "integration.validated");
        assertThat(observed.consumerGroups()).containsExactly("integration-consumer");
        assertThat(observed.businessKey()).isEqualTo("$.orderId");
    }

    @Test
    void une_liste_de_groupes_entre_crochets_est_lue_comme_une_liste() {
        assertThat(ProcessObservation.fromHint("consumer groups [a, b, a]").consumerGroups()).containsExactly("a", "b");
    }

    @Test
    void un_hint_libre_n_est_pas_interprete() {
        assertThat(ProcessObservation.fromHint("regarder les commandes du site vers l'ERP")).isNull();
        assertThat(ProcessObservation.fromHint("  ")).isNull();
        assertThat(ProcessObservation.fromHint(null)).isNull();
    }

    @Test
    void ni_la_file_de_rejets_ni_le_composant_ne_sont_tires_d_un_hint() {
        ProcessObservation observed = ProcessObservation.fromHint(
                "topics [orders.in], DLQ orders.dlq, composant order-service");

        assertThat(observed.dlqTopic()).isNull();
        assertThat(observed.componentId()).isNull();
    }

    @Test
    void une_source_de_rejets_sans_file_de_rejets_est_refusee() {
        assertThatThrownBy(() -> new ProcessObservation(List.of("a"), null, null, null, "a", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void une_observation_vide_ne_passe_pas_pour_une_declaration() {
        MonitoredProcess process = new MonitoredProcess("p", "P", null, "topics [orders.in]", null, null, null,
                new ProcessObservation(List.of(" "), List.of(), "", null, null, null));

        assertThat(process.observation()).isNull();
        assertThat(process.observed().topics()).containsExactly("orders.in");
    }

    @Test
    void la_declaration_typee_passe_avant_le_hint_sans_melange() {
        ProcessObservation declared = new ProcessObservation(List.of("orders.v2"), List.of("worker"), null,
                "orders.dlq", "orders.v2", "order-service");
        MonitoredProcess process = new MonitoredProcess("p", "P", null, "topics [orders.v1], business key $.id",
                null, null, null, declared);

        assertThat(process.observed()).isEqualTo(declared);
        assertThat(process.observed().businessKey()).isNull();
    }

    @Test
    void le_json_relu_redonne_la_meme_observation_sans_champ_parasite() throws Exception {
        ObjectMapper json = new ObjectMapper();
        ProcessObservation declared = new ProcessObservation(List.of("orders.in"), List.of("worker"), "$.id",
                "orders.dlq", "orders.in", "order-service");

        String written = json.writeValueAsString(declared);

        assertThat(written).doesNotContain("empty");
        assertThat(json.readValue(written, ProcessObservation.class)).isEqualTo(declared);
    }

    @Test
    void le_resume_parle_le_vocabulaire_des_outils() {
        assertThat(new ProcessObservation(List.of("a"), List.of("g"), "$.id", "a.dlq", "a", "svc").summary())
                .isEqualTo("topics [a], consumer groups [g], business key $.id, DLQ a.dlq (source a), composant svc");
    }
}
