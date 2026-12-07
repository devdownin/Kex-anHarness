// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.kex.agent.investigation.EpisodicMemory;
import com.kex.agent.investigation.IncidentRecord;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.supervision.SupervisionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@WebMvcTest(OperationalMemoryController.class)
@AutoConfigureMockMvc(addFilters = false)
class OperationalMemoryControllerTest {

    @Autowired MockMvcTester mvc;
    @MockitoBean SkillsService skills;
    @MockitoBean MemoryService memory;
    @MockitoBean EpisodicMemory episodic;
    @MockitoBean SupervisionService supervision;
    @MockitoBean java.time.Clock clock;

    static final Instant AT = Instant.parse("2026-12-04T10:00:00Z");

    @Test
    void rend_les_compartiments_en_snake_case_avec_le_validateur() {
        given(clock.instant()).willReturn(AT);
        given(skills.list("alice")).willReturn(List.of(new LearningEntry("sk-1", "alice", "SKILL", "Titre", "texte", "e",
                null, AT, "PENDING", null, null, null)));
        given(episodic.list("alice")).willReturn(List.of(new IncidentRecord("INC-1", "alice", "INV-1", AT, "Lag", Map.of(),
                "s", "cause", List.of(), null, "ok", "alice")));
        given(memory.list("alice")).willReturn(List.of());
        given(supervision.audit()).willReturn(List.of());

        var response = assertThat(mvc.get().uri("/api/agent/operational-memory")
                .principal(new UsernamePasswordAuthenticationToken("alice", "n/a", List.of()))).hasStatusOk().bodyJson();
        response.extractingPath("$.audit_window").isEqualTo(0);
        response.extractingPath("$.compartments[0].items[0].validation").isEqualTo("PENDING");
        response.extractingPath("$.compartments[1].items[0].validated_by").isEqualTo("alice");
        response.extractingPath("$.compartments[1].available").isEqualTo(true);
    }
}
