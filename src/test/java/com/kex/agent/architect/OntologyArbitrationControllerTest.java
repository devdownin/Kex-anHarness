// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@WebMvcTest(OntologyArbitrationController.class)
@AutoConfigureMockMvc(addFilters = false)
@TestPropertySource(properties = "kex.agent.architect-mission.enabled=true")
class OntologyArbitrationControllerTest {

    private static final String URL = "/api/agent/architect/ontology-arbitrations";

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    OntologyArbitrationService service;

    private org.springframework.test.web.servlet.assertj.MvcTestResult post(String body) {
        return mvc.post().uri(URL).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    @Test
    void arbitre_la_bande_grise_et_retourne_les_propositions() {
        var decision = new OntologyArbitrationService.Decision("AMB-001", "SAME_CONCEPT", "Parcours",
                "Mêmes bornes", 0.85, "stands", "Confirmé", "proposed");
        var expected = new OntologyArbitrationService.Result(1, 1, 0, 0.02, "reader", "challenger",
                List.of(decision), null);
        given(service.arbitrate(any(), any(), any())).willReturn(expected);

        assertThat(post("""
                {"landscapePath":" /out/landscape.json ","reposRoot":" /target ","maxPairs":8,"budgetUsd":0.5}
                """))
                .hasStatusOk()
                .bodyJson()
                .extractingPath("$.recordedCount").isEqualTo(1);

        verify(service).arbitrate("Anonyme", "Anonyme", new OntologyArbitrationService.Request(
                "/out/landscape.json", "/target", 8, 0.5, null, null));
    }

    @Test
    void refuse_un_payload_invalide() {
        assertThat(post("{\"landscapePath\":\"\",\"reposRoot\":\"/target\"}")).hasStatus(400);
        assertThat(post("{\"landscapePath\":\"/l.json\",\"reposRoot\":\"/target\",\"maxPairs\":200}")).hasStatus(400);
        assertThat(post("{\"landscapePath\":\"/l.json\",\"reposRoot\":\"/target\",\"budgetUsd\":100}")).hasStatus(400);
    }

    @Test
    void traduit_les_erreurs_metier_et_indisponibilite_mcp() {
        given(service.arbitrate(any(), any(), any()))
                .willThrow(new IllegalArgumentException("Chemin de paysage invalide"))
                .willThrow(new IllegalStateException("Argos Architect injoignable"));
        String body = "{\"landscapePath\":\"/l.json\",\"reposRoot\":\"/target\"}";

        assertThat(post(body)).hasStatus(400).bodyJson().extractingPath("$.detail").isEqualTo("Chemin de paysage invalide");
        assertThat(post(body)).hasStatus(502).bodyJson().extractingPath("$.detail").isEqualTo("Argos Architect injoignable");
    }

    @Test
    void valide_ou_ecarte_une_paire_amb_par_decision_humaine_gouvernee() {
        given(service.applyHumanDecision(any(), any(), any())).willReturn(
                new OntologyArbitrationService.HumanDecisionResult("AMB-001", "VALIDATE_SYNONYM", "validated", "OK"));

        assertThat(mvc.post().uri(URL + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"landscapePath\":\"/out/l.json\",\"pairId\":\"AMB-001\",\"action\":\"VALIDATE_SYNONYM\",\"canonicalName\":\"Parcours\"}")
                .exchange())
                .hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("validated");

        assertThat(mvc.post().uri(URL + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"landscapePath\":\"/out/l.json\",\"pairId\":\"BAD-1\",\"action\":\"VALIDATE_SYNONYM\"}")
                .exchange()).hasStatus(400);
        assertThat(mvc.post().uri(URL + "/decisions").contentType(MediaType.APPLICATION_JSON)
                .content("{\"landscapePath\":\"/out/l.json\",\"pairId\":\"AMB-001\",\"action\":\"AUTO_MERGE\"}")
                .exchange()).hasStatus(400);
    }
}
