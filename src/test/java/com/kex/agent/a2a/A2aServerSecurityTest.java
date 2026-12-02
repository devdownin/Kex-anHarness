// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La carte se lit sans jeton — un pair doit la lire pour apprendre comment s'authentifier — et le
 * point d'entrée JSON-RPC, lui, reste fermé. Vérifié sur la chaîne de sécurité réelle.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"kex.agent.api-key=secret", "kex.agent.rate-limit.enabled=false",
                "kex.a2a.server.enabled=true", "kex.a2a.server.public-base-url=https://kex.example.com"})
@ActiveProfiles("test")
class A2aServerSecurityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @LocalServerPort
    int port;

    @Test
    void la_carte_est_publique_et_json_rpc_reste_authentifie() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> card = client.send(HttpRequest.newBuilder(
                    URI.create("http://localhost:" + port + "/.well-known/agent-card.json")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(card.statusCode()).isEqualTo(200);
            JsonNode body = JSON.readTree(card.body());
            assertThat(body.path("supportedInterfaces").path(0).path("url").asText())
                    .isEqualTo("https://kex.example.com/api/agent/a2a/v1");
            assertThat(body.path("securitySchemes").has("bearer")).isTrue();

            String rpc = "{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"method\":\"GetTask\",\"params\":{\"id\":\"x\"}}";
            HttpResponse<String> anonymous = client.send(HttpRequest.newBuilder(
                    URI.create("http://localhost:" + port + "/api/agent/a2a/v1"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(rpc)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(anonymous.statusCode()).isEqualTo(401);

            HttpResponse<String> authenticated = client.send(HttpRequest.newBuilder(
                    URI.create("http://localhost:" + port + "/api/agent/a2a/v1"))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer secret")
                    .header("A2A-Version", "1.0")
                    .POST(HttpRequest.BodyPublishers.ofString(rpc)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(authenticated.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(authenticated.body()).path("error").path("code").asInt()).isEqualTo(-32001);
        }
    }
}
