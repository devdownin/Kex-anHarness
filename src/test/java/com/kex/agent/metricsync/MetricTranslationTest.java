// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.kafka.MetricReconciliationContract.Command;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Le vocabulaire fermé : ce qui se traduit, et ce qui est écarté avec sa raison plutôt qu'approché. */
class MetricTranslationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode manifest(String nfr, String consumes, String produces) throws Exception {
        return MAPPER.readTree("""
                {"kafka":{"consumes":[%s],"produces":[%s]},
                 "flow_links":[{"process_id":"p1","step_name":"s","input_topic":"in.a","output_topic":"out.a"}],
                 "environments":{"prod":{"topic_prefix":"prod."}},
                 "nfrs":[%s]}""".formatted(consumes, produces, nfr));
    }

    private static String nfr(String metric, String unit, String aggregation, String comparator, String extra) {
        return """
                {"id":"N1","metric":"%s","unit":"%s","aggregation":"%s","data_source":"kafka_explorer",
                 "threshold":{"comparator":"%s","value":5}%s}""".formatted(metric, unit, aggregation, comparator, extra);
    }

    private static final String TWO_CONSUMED = """
            {"logical_topic":"in.a","consumer_group":"g1"},{"logical_topic":"in.b","consumer_group":"g2"}""";

    @Test
    void un_retard_de_consommateur_ambigu_est_ecarte_au_lieu_d_etre_choisi() throws Exception {
        MetricTranslation.Plan plan = MetricTranslation.translate("c", manifest(
                nfr("consumer_time_lag", "ms", "max", "lte", ""), TWO_CONSUMED, ""), "prod");

        assertThat(plan.commands()).isEmpty();
        assertThat(plan.skipped()).singleElement().satisfies(s -> assertThat(s.reason()).contains("2 couple(s)"));
    }

    @Test
    void la_portee_processus_leve_l_ambiguite_par_les_liens_de_flux() throws Exception {
        MetricTranslation.Plan plan = MetricTranslation.translate("c", manifest(
                nfr("consumer_time_lag", "ms", "avg", "lte", ",\"scope\":\"process\",\"process_id\":\"p1\""),
                TWO_CONSUMED, ""), "prod");

        assertThat(plan.commands()).singleElement().satisfies(c -> {
            assertThat(c.metric().get("templateParams")).isEqualTo(Map.of("topic", "prod.in.a", "group", "g1",
                    "aggregation", "AVG"));
            assertThat(c.metric().get("criticalThreshold")).isEqualTo(5d);
            assertThat(c.metric().get("name")).isEqualTo("argos_c_n1");
            assertThat(c.state()).isEqualTo("ACTIVE");
        });
    }

    @Test
    void unite_agregation_et_metrique_inconnues_sont_ecartees_avec_leur_raison() throws Exception {
        String consumed = "{\"logical_topic\":\"in.a\",\"consumer_group\":\"g1\"}";
        assertThat(MetricTranslation.translate("c", manifest(nfr("consumer_time_lag", "ratio", "max", "lte", ""),
                consumed, ""), "prod").skipped()).singleElement().satisfies(s -> assertThat(s.reason()).contains("ratio"));
        assertThat(MetricTranslation.translate("c", manifest(nfr("consumer_time_lag", "ms", "p95", "lte", ""),
                consumed, ""), "prod").skipped()).singleElement().satisfies(s -> assertThat(s.reason()).contains("p95"));
        assertThat(MetricTranslation.translate("c", manifest(nfr("transit_latency", "ms", "p95", "lte", ""),
                consumed, ""), "prod").skipped()).singleElement()
                .satisfies(s -> assertThat(s.reason()).contains("transit_latency", "pas de modèle"));
        assertThat(MetricTranslation.translate("c", manifest(nfr("latest_record_age", "min", "max", "lte", ""),
                "", "{\"logical_topic\":\"out.a\"}"), "prod").skipped()).hasSize(1);
        assertThat(MetricTranslation.translate("c", manifest(nfr("latest_record_age", "ms", "max", "lte", ""),
                "", ""), "prod").skipped()).singleElement().satisfies(s -> assertThat(s.reason()).contains("0 topic"));
    }

    @Test
    void un_seuil_vers_le_bas_n_est_pas_porte_sur_la_carte() throws Exception {
        Command command = MetricTranslation.translate("c", manifest(nfr("latest_record_age", "ms", "max", "gt", ""),
                "", "{\"logical_topic\":\"out.a\"}"), "staging").commands().get(0);

        assertThat(command.metric()).doesNotContainKey("criticalThreshold");
        assertThat(command.metric().get("templateParams")).isEqualTo(Map.of("measurement", "LATEST_RECORD_AGE",
                "topic", "out.a"));
    }

    @Test
    void les_cles_d_un_composant_ne_debordent_pas_sur_un_autre() {
        assertThat(MetricTranslation.ownsKey("order/N1/prod", "order", "prod")).isTrue();
        assertThat(MetricTranslation.ownsKey("order-v2/N1/prod", "order", "prod")).isFalse();
        assertThat(MetricTranslation.ownsKey("order/N1/preprod", "order", "prod")).isFalse();
        assertThat(MetricTranslation.ownsKey("order//prod", "order", "prod")).isFalse();
        assertThat(MetricTranslation.ownsKey(null, "order", "prod")).isFalse();
    }
}
