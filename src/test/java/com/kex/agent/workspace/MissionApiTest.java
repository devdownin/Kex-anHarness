// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "kex.agent.api-key=admin-secret", "kex.agent.rate-limit.enabled=false",
        "kex.agent.api-keys.alice=alice-secret", "kex.agent.api-key-roles.alice=CHAT", "kex.agent.api-key-tenants.alice=team",
        "kex.agent.api-keys.bob=bob-secret", "kex.agent.api-key-roles.bob=CHAT", "kex.agent.api-key-tenants.bob=team",
        "kex.agent.api-keys.carol=carol-secret", "kex.agent.api-key-roles.carol=CHAT", "kex.agent.api-key-tenants.carol=other" })
@ActiveProfiles("test")
class MissionApiTest {

    @LocalServerPort
    int port;

    @MockitoBean
    AgentService agent;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) throws Exception {
        var path = Files.createTempDirectory("kex-mission-api");
        registry.add("kex.agent.workspace.storage-directory", path::toString);
    }

    private HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/agent/workspace" + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try (var client = HttpClient.newHttpClient()) {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void flux_missions_equipe_est_ouvert_au_role_chat_isole_par_locataire_et_exige_des_preuves() throws Exception {
        assertThat(call("GET", "/missions", null, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/missions/catalog", "alice-secret", null).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/missions", "alice-secret", "{\"templateId\":\"unknown\",\"subject\":\"x\"}").statusCode())
                .isEqualTo(400);

        var started = call("POST", "/missions", "alice-secret",
                "{\"templateId\":\"diagnose-incident\",\"subject\":\"orders.events\"}");
        assertThat(started.statusCode()).isEqualTo(201);
        var json = new ObjectMapper();
        String missionId = json.readTree(started.body()).path("id").asText();

        // Validation humaine refusée avant exécution outillée (409 Conflict).
        assertThat(call("POST", "/missions/" + missionId + "/verify", "alice-secret", "{}").statusCode()).isEqualTo(409);

        // Exécute une demande réelle avec outil et rapport structuré.
        String structured = "{\"kind\":\"result\",\"observations\":\"Lag 0 sur P0\",\"uncertainties\":\"P1 non lu\",\"nextAction\":\"Contrôler P1\"}";
        when(agent.stream(anyString(), anyString(), anyString())).thenAnswer(inv -> new AgentStream(
                inv.getArgument(1),
                Flux.just(new AgentEvent.ToolCall("kex_consumer_lag", 15, false), new AgentEvent.Token(structured))));

        var stream = call("POST", "/requests/stream", "alice-secret", "{\"message\":\"Diagnostique orders\"}");
        assertThat(stream.statusCode()).isEqualTo(200);
        String requestId = json.readTree(call("GET", "/requests", "alice-secret", null).body()).get(0).path("id").asText();

        // Carol (autre locataire) ne voit pas et ne peut pas attacher la mission de team.
        assertThat(call("POST", "/missions/" + missionId + "/verify", "carol-secret", "{}").statusCode()).isEqualTo(404);

        var attached = call("POST", "/missions/" + missionId + "/attach", "alice-secret",
                "{\"requestId\":\"" + requestId + "\"}");
        assertThat(attached.statusCode()).isEqualTo(200);
        assertThat(json.readTree(attached.body()).path("stage").asText()).isEqualTo("READY_FOR_REVIEW");

        var verified = call("POST", "/missions/" + missionId + "/verify", "alice-secret", "{\"note\":\"Validé\"}");
        assertThat(verified.statusCode()).isEqualTo(200);
        assertThat(json.readTree(verified.body()).path("stage").asText()).isEqualTo("VERIFIED");

        // Bob (même équipe team) voit le badge collectif acquis sans classement individuel.
        var bobSummary = json.readTree(call("GET", "/missions", "bob-secret", null).body());
        assertThat(bobSummary.path("verifiedCount").asInt()).isEqualTo(1);
        assertThat(bobSummary.path("badges").get(0).path("earned").asBoolean()).isTrue();

        var carolSummary = json.readTree(call("GET", "/missions", "carol-secret", null).body());
        assertThat(carolSummary.path("verifiedCount").asInt()).isZero();
    }
}
