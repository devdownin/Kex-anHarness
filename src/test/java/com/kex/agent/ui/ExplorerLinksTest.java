// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExplorerLinksTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final ExplorerLinks links = new ExplorerLinks(new ExplorerUiProperties("https://explorer.example/kafka/"));

    private static JsonNode json(String text) throws Exception {
        return JSON.readTree(text);
    }

    @Test
    void sans_adresse_configuree_il_n_y_a_aucun_lien() throws Exception {
        ExplorerLinks none = new ExplorerLinks(new ExplorerUiProperties(null));
        assertThat(none.href("kex_cluster_health", json("{}"), Map.of())).isEmpty();
        assertThat(none.topic("orders")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "explorer:8080", "ftp://x/", "https:///sans-hote", "http://u:p@x/",
            "http://x/?a=1", "http://x/#a", "pas une adresse"})
    void une_adresse_inutilisable_empeche_le_demarrage(String url) {
        assertThatThrownBy(() -> new ExplorerUiProperties(url)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("kex.ui.a2ui.explorer.base-url");
    }

    @Test
    void un_topic_s_ouvre_sur_sa_page_nom_encode() throws Exception {
        assertThat(links.href("kex_consumer_lag", json("{\"data\":{\"topic\":\"orders/v 1\"}}"), null))
                .contains("https://explorer.example/kafka/topic/orders%2Fv%201");
        assertThat(links.href("kex_dlq_diagnosis", json("{\"data\":{\"queueTopic\":\"orders.dlq\"}}"), null))
                .contains("https://explorer.example/kafka/topic/orders.dlq");
        assertThat(links.href("kex_topic_activity", json("{\"data\":[{\"topic\":\"a\"}]}"), null))
                .contains("https://explorer.example/kafka/topic/a");
        assertThat(links.href("kex_topic_activity", json("{\"data\":[{\"topic\":\"a\"},{\"topic\":\"b\"}]}"), null)).isEmpty();
        assertThat(links.href("kex_consumer_lag", json("{\"data\":{}}"), null)).isEmpty();
    }

    @Test
    void une_trace_se_rejoue_avec_ses_criteres() {
        assertThat(links.href("kex_trace_key", null, Map.of("value", "ORD 1&x", "mode", "EXACT_KEY",
                "topics", List.of("a", "b"), "withinMinutes", 60)))
                .contains("https://explorer.example/kafka/stream-flow?key=ORD%201%26x&exact=1&topics=a%2Cb&window=60");
        assertThat(links.href("kex_trace_key", null, Map.of("value", "7", "mode", "FIELD", "path", "order.id")))
                .contains("https://explorer.example/kafka/stream-flow?key=7&path=order.id");
        assertThat(links.href("kex_trace_key", null, Map.of("value", "7")))
                .contains("https://explorer.example/kafka/stream-flow?key=7");
    }

    /** La page de trace ne sait pas viser un en-tête : un lien y chercherait autre chose. */
    @Test
    void une_lecture_qu_explorer_ne_sait_pas_rejouer_n_a_pas_de_lien() {
        assertThat(links.href("kex_trace_key", null, Map.of("value", "7", "mode", "HEADER", "headerName", "h"))).isEmpty();
        assertThat(links.href("kex_trace_key", null, Map.of("value", "7", "mode", "FIELD"))).isEmpty();
        assertThat(links.href("kex_trace_key", null, null)).isEmpty();
        assertThat(links.href("kex_resume_trace", null, Map.of("resumeToken", "t"))).isEmpty();
        assertThat(links.href(null, null, null)).isEmpty();
    }

    @Test
    void une_requete_s_ouvre_dans_l_editeur_sauf_trop_longue() {
        assertThat(links.href("kex_sql_query", null, Map.of("sql", "SELECT 1")))
                .contains("https://explorer.example/kafka/query?sql=SELECT%201");
        assertThat(links.href("kex_sql_query", null, Map.of("sql", "x".repeat(3000)))).isEmpty();
        assertThat(links.href("kex_cluster_health", null, null)).contains("https://explorer.example/kafka/cluster");
        assertThat(links.href("kex_forecast_metric", null, null)).contains("https://explorer.example/kafka/metrics");
        assertThat(links.href("kex_list_predicted_threshold_breaches", null, null)).contains("https://explorer.example/kafka/metrics");
        assertThat(links.href("kex_consumer_lag_trend", null, Map.of("topic", "orders", "groupId", "billing")))
                .contains("https://explorer.example/kafka/topic/orders");
        assertThat(links.href("kex_consumer_lag_trend", null, null)).isEmpty();
    }
}
