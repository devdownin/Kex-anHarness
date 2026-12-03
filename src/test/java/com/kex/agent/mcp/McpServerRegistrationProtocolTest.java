// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class McpServerRegistrationProtocolTest {

    @Test
    void sans_protocole_un_serveur_reste_en_2025_comme_avant_que_le_champ_existe() {
        var registration = new McpServerRegistration("a", "HTTP", "https://mcp.example.net", "/mcp", null, Map.of(), null,
                List.of(), Map.of(), true, Set.of(), Map.of());

        assertThat(registration.protocol()).isEqualTo("LEGACY");
    }

    @Test
    void un_enregistrement_persiste_avant_le_champ_se_relit_en_legacy() throws Exception {
        String stored = "{\"connection\":\"ancien\",\"transport\":\"HTTP\",\"url\":\"https://mcp.example.net\","
                + "\"endpoint\":\"/mcp\",\"enabled\":true}";

        var registration = new ObjectMapper().readValue(stored, McpServerRegistration.class);

        assertThat(registration.protocol()).isEqualTo("LEGACY");
        assertThat(registration.connection()).isEqualTo("ancien");
    }

    @Test
    void le_protocole_se_normalise() {
        var registration = new McpServerRegistration("a", "HTTP", "https://mcp.example.net", "/mcp", null, Map.of(), null,
                List.of(), Map.of(), true, Set.of(), Map.of(), " modern ");

        assertThat(registration.protocol()).isEqualTo("MODERN");
    }
}
