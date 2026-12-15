// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.time.Instant;
import java.util.List;

import com.kex.agent.proposal.ProposalConflictException;
import com.kex.agent.proposal.ProposalForbiddenException;
import com.kex.agent.proposal.ProposalNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MetricSyncControllerTest {

    private final MetricSyncService sync = mock(MetricSyncService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new MetricSyncController(sync)).build();
    private final TestingAuthenticationToken bob = new TestingAuthenticationToken("bob", null, "ROLE_OPERATOR");

    @Test
    void appliquer_rend_403_409_404_422_selon_le_cas() throws Exception {
        when(sync.apply("a", "bob")).thenThrow(new ProposalForbiddenException("approbateur"));
        when(sync.apply("b", "bob")).thenThrow(new ProposalConflictException("PROPOSED"));
        when(sync.apply("c", "bob")).thenThrow(new ProposalNotFoundException("c"));
        when(sync.apply("d", "bob")).thenThrow(new IllegalStateException("manifeste introuvable"));

        mvc.perform(post("/api/agent/supervision/proposals/a/apply").principal(bob)).andExpect(status().isForbidden());
        mvc.perform(post("/api/agent/supervision/proposals/b/apply").principal(bob)).andExpect(status().isConflict());
        mvc.perform(post("/api/agent/supervision/proposals/c/apply").principal(bob)).andExpect(status().isNotFound());
        mvc.perform(post("/api/agent/supervision/proposals/d/apply").principal(bob))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void plan_et_derive_se_lisent() throws Exception {
        when(sync.plan("a")).thenReturn(new MetricTranslation.Plan("order-service", "prod", List.of(),
                List.of(new MetricTranslation.Skipped("N1", "NON_SUPERVISED"))));
        when(sync.drift()).thenReturn(List.of(new MetricSyncService.DriftReport("order-service", "a", "c1",
                Instant.parse("2026-12-10T10:00:00Z"), MetricSyncService.DriftStatus.DRIFTED, List.of("x"))));

        mvc.perform(get("/api/agent/supervision/proposals/a/plan")).andExpect(jsonPath("$.skipped[0].nfrId").value("N1"));
        mvc.perform(get("/api/agent/supervision/sync/drift")).andExpect(jsonPath("$[0].status").value("DRIFTED"));
    }
}
