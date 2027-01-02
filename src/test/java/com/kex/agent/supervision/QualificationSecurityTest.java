// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verrouille la matrice d'accès HTTP sur la qualification d'autonomie et les runbooks structurés :
 * lecture pour {@code OPERATOR}/{@code ADMIN}, requalification réservée {@code ADMIN} avec audit.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "kex.agent.api-key=admin-secret",
        "kex.agent.rate-limit.enabled=false",
        "kex.agent.investigation.enabled=true",
        "kex.agent.api-keys.operator=ops-secret",
        "kex.agent.api-key-roles.operator=OPERATOR",
        "kex.agent.api-keys.chat=chat-secret"
})
@ActiveProfiles("test")
class QualificationSecurityTest {

    @LocalServerPort
    int port;

    private HttpResponse<String> send(String method, String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        builder.method(method, HttpRequest.BodyPublishers.noBody());
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void requalification_reservee_admin_et_tracee_a_l_audit() throws Exception {
        String requalifyPath = "/api/agent/supervision/qualifications/orders/RESTART_CONSUMER/requalify";

        assertThat(send("GET", "/api/agent/supervision/qualifications", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/agent/supervision/qualifications", "ops-secret").statusCode()).isEqualTo(200);
        assertThat(send("GET", "/api/agent/supervision/qualifications", "admin-secret").statusCode()).isEqualTo(200);

        // OPERATOR et CHAT ne peuvent pas requalifier un couple rétrogradé.
        assertThat(send("POST", requalifyPath, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", requalifyPath, "chat-secret").statusCode()).isEqualTo(403);
        assertThat(send("POST", requalifyPath, "ops-secret").statusCode()).isEqualTo(403);

        // ADMIN requalifie et l'action est journalisée dans l'audit.
        HttpResponse<String> ok = send("POST", requalifyPath, "admin-secret");
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(ok.body()).contains("\"processId\":\"orders\"").contains("\"downgraded\":false");

        HttpResponse<String> audit = send("GET", "/api/agent/supervision/audit", "admin-secret");
        assertThat(audit.statusCode()).isEqualTo(200);
        assertThat(audit.body()).contains("Requalification autonomie orders/RESTART_CONSUMER");
    }

    @Test
    void expose_le_catalogue_des_runbooks_avec_statut_de_peremption() throws Exception {
        assertThat(send("GET", "/api/agent/investigations/runbooks", null).statusCode()).isEqualTo(401);
        HttpResponse<String> response = send("GET", "/api/agent/investigations/runbooks", "ops-secret");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains("RB-KAFKA-CONSUMER-LAG")
                .contains("RB-KAFKA-REBALANCE-STORM")
                .contains("RB-KAFKA-DLQ-SPIKE")
                .contains("\"stale\":");
    }
}
