// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import com.kex.agent.architect.ArchitectMission.Status;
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

@WebMvcTest(ArchitectMissionController.class)
@AutoConfigureMockMvc(addFilters = false)
@TestPropertySource(properties = "kex.agent.architect-mission.enabled=true")
class ArchitectMissionControllerTest {

    private static final String URL = "/api/agent/architect/missions";
    private static final ArchitectMission MISSION = new ArchitectMission("m1", "/target", "/out", "Alice", Status.RUNNING,
            "Lecture du code", "OrderController", 3, Map.of("reading", "3/39"), null, Instant.EPOCH, Instant.EPOCH);

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    ArchitectMissionService missions;

    private org.springframework.test.web.servlet.assertj.MvcTestResult post(String body) {
        return mvc.post().uri(URL).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    @Test
    void lance_suit_et_arrete_une_mission() {
        given(missions.start(any(), any(), any())).willReturn(MISSION);
        given(missions.list(any())).willReturn(List.of(MISSION));
        given(missions.get(any(), any())).willReturn(MISSION);
        given(missions.stop(any(), any())).willReturn(MISSION);

        assertThat(post("{\"source\":\" /target \",\"outputDir\":\"/out\",\"budgetUsd\":2}")).hasStatus(202).bodyJson().extractingPath("$.id").isEqualTo("m1");
        verify(missions).start("Anonyme", "Anonyme", new ArchitectMission.Request("/target", "/out", null, null, 2.0));
        assertThat(mvc.get().uri(URL)).hasStatusOk().bodyJson().extractingPath("$[0].progress.reading").isEqualTo("3/39");
        assertThat(mvc.get().uri(URL + "/m1")).hasStatusOk();
        assertThat(mvc.post().uri(URL + "/m1/stop")).hasStatusOk();
    }

    @Test
    void refuse_une_demande_incomplete_ou_un_budget_absurde() {
        assertThat(post("{\"source\":\"\",\"outputDir\":\"/out\"}")).hasStatus(400);
        assertThat(post("{\"source\":\"/t\",\"outputDir\":\"/out\",\"budgetUsd\":9000}")).hasStatus(400);
        assertThat(post("{\"source\":\"/t\",\"outputDir\":\"/out\",\"depth\":\"tout\"}")).hasStatus(400);
    }

    @Test
    void dit_pourquoi_une_mission_ne_part_pas() {
        given(missions.start(any(), any(), any())).willThrow(new IllegalStateException("Une mission écrit déjà dans ce dossier."))
                .willThrow(new IllegalArgumentException("`ai: false`"));
        String body = "{\"source\":\"/t\",\"outputDir\":\"/out\"}";
        assertThat(post(body)).hasStatus(409).bodyJson().extractingPath("$.detail").isEqualTo("Une mission écrit déjà dans ce dossier.");
        assertThat(post(body)).hasStatus(400).bodyJson().extractingPath("$.detail").isEqualTo("`ai: false`");
        given(missions.get(any(), any())).willThrow(new NoSuchElementException("Mission inconnue : x"));
        assertThat(mvc.get().uri(URL + "/x")).hasStatus(404);
    }
}
