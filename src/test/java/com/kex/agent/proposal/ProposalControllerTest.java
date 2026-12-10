// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProposalControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    @TempDir
    Path directory;

    private MockMvc mvc;
    private String id;

    @BeforeEach
    void setUp() {
        FileProposalRepository repository = new FileProposalRepository(MAPPER, directory);
        id = ProposalService.idOf("order-service", "c1");
        repository.create(new SupervisionProposal(id, "order-service", "c1", "sha256:x", "team-orders", "sha256:s",
                new ProposalContent(List.of(), List.of(), List.of(), List.of()), ProposalState.PROPOSED, 0,
                Instant.parse("2026-12-10T10:00:00Z"), null, List.of()));
        ProposalService service = new ProposalService(repository,
                new ProposalProperties(Map.of("team-orders", List.of("alice")), "/inutilise"), MAPPER,
                Clock.fixed(Instant.parse("2026-12-10T11:00:00Z"), ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new ProposalController(service)).build();
    }

    @Test
    void trancher_rend_403_409_404_400_selon_le_cas() throws Exception {
        var mallory = new TestingAuthenticationToken("mallory", null, "ROLE_OPERATOR");
        var alice = new TestingAuthenticationToken("alice", null, "ROLE_OPERATOR");

        mvc.perform(post("/api/agent/supervision/proposals/" + id + "/approve").principal(mallory))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/agent/supervision/proposals/" + id + "/reject").principal(alice)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/agent/supervision/proposals/" + id + "/approve").principal(alice))
                .andExpect(status().isOk()).andExpect(jsonPath("$.approvedBy").value("alice"));
        mvc.perform(post("/api/agent/supervision/proposals/" + id + "/approve").principal(alice))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/agent/supervision/proposals/" + "0".repeat(8) + "-0000-0000-0000-" + "0".repeat(12)
                + "/approve").principal(alice)).andExpect(status().isNotFound());

        mvc.perform(get("/api/agent/supervision/proposals").param("state", "APPROVED"))
                .andExpect(jsonPath("$[0].id").value(id));
        mvc.perform(get("/api/agent/supervision/proposals/" + id)).andExpect(jsonPath("$.state").value("APPROVED"));
        mvc.perform(get("/api/agent/supervision/proposals/inconnue")).andExpect(status().isNotFound());
    }

    @Test
    void un_admin_tranche_sans_etre_declare_pour_le_proprietaire() throws Exception {
        mvc.perform(post("/api/agent/supervision/proposals/" + id + "/reject")
                        .principal(new TestingAuthenticationToken("root", null, "ROLE_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"hors périmètre\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("REJECTED"));
    }
}
