// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.util.List;

import com.kex.agent.config.RoutingDecision;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;

@WebMvcTest(KafkaSqlAssistController.class)
@AutoConfigureMockMvc(addFilters = false)
class KafkaSqlAssistControllerTest {

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    KafkaSqlAssistService sqlAssist;

    @Test
    void retourne_la_reponse_sql_gouvernee_avec_routage() {
        var routing = new RoutingDecision("SQL", "SQL", "sql-ep", "OPENAI", "qwen-sql", false, List.of(), "ok");
        given(sqlAssist.assist(eq("Anonyme"), any(KafkaSqlAssistRequest.class)))
                .willReturn(new KafkaSqlAssistResponse(
                        "c-1", "FLINK_SQL", "SELECT * FROM orders", "Lit orders",
                        true, "VALID", "Plan valide", 1, List.of(),
                        "Relire la requête validée puis l'exécuter manuellement dans Kafka SQL Explorer.",
                        routing));

        var response = mvc.post().uri("/api/agent/kafka/sql/assist")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"conversationId":"c-1","question":"Lister orders","dialect":"FLINK_SQL"}""");

        assertThat(response).hasStatusOk();
        assertThat(response).bodyJson().extractingPath("$.validated").isEqualTo(true);
        assertThat(response).bodyJson().extractingPath("$.routing.endpoint").isEqualTo("sql-ep");
    }

    @Test
    void rejette_une_question_vide_ou_un_dialecte_inconnu() {
        assertThat(mvc.post().uri("/api/agent/kafka/sql/assist")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"question":" "}"""))
                .hasStatus(400);

        assertThat(mvc.post().uri("/api/agent/kafka/sql/assist")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"question":"SELECT 1","dialect":"ORACLE"}"""))
                .hasStatus(400);
    }
}
