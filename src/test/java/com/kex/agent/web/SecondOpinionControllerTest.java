// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.util.List;

import com.kex.agent.agent.SecondOpinionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@WebMvcTest(SecondOpinionController.class)
@AutoConfigureMockMvc(addFilters = false)
class SecondOpinionControllerTest {

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    SecondOpinionService opinions;

    @Test
    void transmet_l_echange_et_ses_preuves_et_rend_l_avis() {
        given(opinions.review("Anonyme", "Quel retard ?", "12",
                List.of(new SecondOpinionService.Evidence("kex_consumer_lag", null, "{}")), "local"))
                .willReturn(new SecondOpinionService.Opinion(SecondOpinionService.Verdict.DESACCORD, "Non.",
                        List.of("Le relevé dit 15"), "autre", false, null));

        assertThat(mvc.post().uri("/api/agent/chat/second-opinion").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"question":"Quel retard ?","answer":"12","endpoint":"local",
                         "evidence":[{"tool":"kex_consumer_lag","result":"{}"}]}"""))
                .hasStatusOk().bodyJson().extractingPath("$.verdict").isEqualTo("DESACCORD");
    }

    @Test
    void refuse_une_demande_sans_reponse_ou_une_preuve_sans_outil() {
        assertThat(mvc.post().uri("/api/agent/chat/second-opinion").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"question":"q"}""")).hasStatus4xxClientError();
        assertThat(mvc.post().uri("/api/agent/chat/second-opinion").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"question":"q","answer":"r","evidence":[{"result":"{}"}]}""")).hasStatus4xxClientError();
    }
}
