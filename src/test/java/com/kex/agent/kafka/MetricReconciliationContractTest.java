// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MetricReconciliationContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void la_requete_a_la_forme_que_le_controleur_de_l_explorer_lie() throws Exception {
        var request = new MetricReconciliationContract.Request("argos", List.of(
                new MetricReconciliationContract.Command("k1", "ACTIVE", Map.of("name", "orders_lag",
                        "type", "GAUGE", "templateType", "CONSUMER_TIME_LAG",
                        "templateParams", Map.of("topic", "t", "group", "g"))),
                new MetricReconciliationContract.Command("k2", "DEPRECATED", null)));

        // La forme du corps lié par McpMetricReconciliationControllerTest côté Explorer.
        assertThat(JSON.readTree(JSON.writeValueAsString(request))).isEqualTo(JSON.readTree("""
                {"managedBy":"argos","commands":[
                  {"externalKey":"k1","state":"ACTIVE","metric":{"name":"orders_lag","type":"GAUGE",
                    "templateType":"CONSUMER_TIME_LAG","templateParams":{"topic":"t","group":"g"}}},
                  {"externalKey":"k2","state":"DEPRECATED","metric":null}]}"""));
    }

    @Test
    void la_reponse_se_lit_et_un_champ_ajoute_par_l_explorer_ne_casse_rien() throws Exception {
        var response = JSON.readValue("""
                {"commandId":"cmd-7","served":"2.16.0","outcomes":[
                  {"externalKey":"k1","metricId":"managed-x","result":"CREATED","state":"ACTIVE",
                   "commandId":"cmd-7","error":null,"newField":1},
                  {"externalKey":"k2","metricId":"managed-y","result":"REJECTED","state":null,
                   "commandId":"cmd-7","error":"template"}]}""", MetricReconciliationContract.Response.class);

        assertThat(response.commandId()).isEqualTo("cmd-7");
        assertThat(response.outcomes()).extracting(MetricReconciliationContract.Outcome::result)
                .containsExactly("CREATED", "REJECTED")
                .allMatch(MetricReconciliationContract.RESULTS::contains);
        assertThat(response.outcomes().get(1).error()).isEqualTo("template");
    }

    @Test
    void le_marqueur_de_gestion_se_lit_et_les_etats_declarables_sont_des_etats() throws Exception {
        var management = JSON.readValue("""
                {"managedBy":"argos","externalKey":"k1","state":"DEPRECATED","lastCommandId":"c2",
                 "stateChangedAt":1765280000000}""", MetricReconciliationContract.Management.class);

        assertThat(management.state()).isIn(MetricReconciliationContract.STATES);
        assertThat(management.stateChangedAt()).isEqualTo(1765280000000L);
        assertThat(MetricReconciliationContract.STATES).containsAll(MetricReconciliationContract.DECLARABLE_STATES);
    }
}
