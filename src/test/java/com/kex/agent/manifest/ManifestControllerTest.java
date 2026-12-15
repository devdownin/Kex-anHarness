// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ManifestControllerTest {

    private final ManifestService service = new ManifestService(new InMemoryManifestStore(), new ObjectMapper(),
            Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC));
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ManifestController(service,
            new StaticListableBeanFactory().getBeanProvider(ManifestCatchUp.class))).build();

    @Test
    void neuf_201_identique_200_autre_contrat_409_invalide_400() throws Exception {
        String c1 = ManifestServiceTest.manifest("c1");
        mvc.perform(post("/api/agent/supervision/manifests").contentType(MediaType.APPLICATION_JSON).content(c1))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(post("/api/agent/supervision/manifests").contentType(MediaType.APPLICATION_JSON).content(c1))
                .andExpect(status().isOk());
        mvc.perform(post("/api/agent/supervision/manifests").contentType(MediaType.APPLICATION_JSON)
                        .content(ManifestServiceTest.manifest("c1", "OrderPlaced")))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/agent/supervision/manifests").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"schema_version\":\"1.0.0\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.reasons").isArray());

        mvc.perform(get("/api/agent/supervision/manifests")).andExpect(jsonPath("$[0].commit").value("c1"));
        mvc.perform(get("/api/agent/supervision/manifests/order-service")).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void le_rattrapage_sans_depot_repond_503() throws Exception {
        mvc.perform(post("/api/agent/supervision/manifests/catch-up")).andExpect(status().isServiceUnavailable());
    }
}
