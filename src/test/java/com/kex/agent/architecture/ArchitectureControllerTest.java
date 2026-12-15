// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.manifest.InMemoryManifestStore;
import com.kex.agent.manifest.ManifestService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ArchitectureControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC);

    private final ManifestService manifests = new ManifestService(new InMemoryManifestStore(), MAPPER, CLOCK);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ArchitectureController(
            new ArchitectureReconciliation(manifests, new InMemoryArchitectureSnapshotStore(10), MAPPER, CLOCK))).build();

    @Test
    void sans_manifeste_il_n_y_a_pas_d_instantane() throws Exception {
        mvc.perform(post("/api/agent/supervision/architecture/snapshots")).andExpect(status().isNotFound());
        mvc.perform(get("/api/agent/supervision/architecture/snapshots/latest")).andExpect(status().isNotFound());
        mvc.perform(get("/api/agent/supervision/architecture/snapshots")).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void un_instantane_se_relit_par_son_identifiant() throws Exception {
        manifests.receive(com.kex.agent.manifest.ManifestServiceTestSupport.manifest("c1"),
                com.kex.agent.manifest.ManifestOrigin.API, null, null, null);

        String id = MAPPER.readTree(mvc.perform(post("/api/agent/supervision/architecture/snapshots"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asText();

        mvc.perform(get("/api/agent/supervision/architecture/snapshots/" + id))
                .andExpect(jsonPath("$.manifests[0].componentId").value("order-service"));
        mvc.perform(get("/api/agent/supervision/architecture/snapshots/latest")).andExpect(jsonPath("$.id").value(id));
        mvc.perform(get("/api/agent/supervision/architecture/snapshots/sha256:inconnu")).andExpect(status().isNotFound());
    }
}
