// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"kex.agent.api-key=secret", "kex.agent.api-keys.chat=chat-secret", "kex.agent.rate-limit.enabled=false",
                "kex.ui.a2ui.enabled=true"})
@ActiveProfiles("test")
class ApiSecurityTest {

    @LocalServerPort
    int port;

    @Test
    void refuse_un_appel_sans_jeton() throws Exception {
        assertThat(status("/api/agent/mcp/servers", null)).isEqualTo(401);
    }

    @Test
    void refuse_un_mauvais_jeton() throws Exception {
        assertThat(status("/api/agent/mcp/servers", "Bearer faux")).isEqualTo(401);
    }

    @Test
    void accepte_le_jeton_configure() throws Exception {
        assertThat(status("/api/agent/mcp/servers", "Bearer secret")).isEqualTo(200);
    }

    @Test
    void accepte_un_post_authentifie_sans_jeton_csrf() throws Exception {
        // La protection CSRF n'est levée que sur /api/** : un POST porteur du bearer doit aboutir
        // à la logique métier (404 : connexion inconnue), pas être refusé en 403 par le filtre CSRF.
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/agent/mcp/servers/inconnu/tools/x"))
                .header("Authorization", "Bearer secret")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
        }
    }

    @Test
    void la_configuration_du_modele_reste_fermee() throws Exception {
        // Elle rend le point d'accès, le prompt système et la présence d'une clé : la forme de
        // l'API est publique, la configuration de l'instance ne l'est pas.
        assertThat(status("/api/agent/llm", null)).isEqualTo(401);
        assertThat(status("/api/agent/llm", "Bearer secret")).isEqualTo(200);
    }

    @Test
    void previsions_et_historiques_restent_authentifies() throws Exception {
        for (String path : new String[] {"/api/agent/forecasts/metrics", "/api/agent/forecasts/breaches",
                "/api/agent/forecasts/series/unknown", "/api/agent/forecasts/series/unknown/resources"}) {
            assertThat(status(path, null)).isEqualTo(401);
            assertThat(status(path, "Bearer secret")).isEqualTo(200);
        }
    }

    @Test
    void laisse_passer_la_sonde_de_sante() throws Exception {
        assertThat(status("/actuator/health", null)).isEqualTo(200);
    }

    private int status(String path, String authorization) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    @Test
    void expose_les_metriques_mais_pas_sans_jeton() throws Exception {
        // /actuator/prometheus porte le modèle, le volume de jetons et les outils appelés :
        // il ne suit pas /health en permitAll.
        assertThat(status("/actuator/prometheus", null)).isEqualTo(401);
        assertThat(status("/actuator/prometheus", "Bearer secret")).isEqualTo(200);
    }

    @Test
    void publie_la_specification_sans_ouvrir_l_api() throws Exception {
        // La forme de l'API est déjà publique ; ce sont les routes qui agissent qui sont fermées.
        assertThat(status("/v3/api-docs", null)).isEqualTo(200);
        assertThat(status("/swagger-ui/index.html", null)).isEqualTo(200);
        assertThat(status("/api/agent/mcp/servers", null)).isEqualTo(401);
    }

    @Test
    void la_specification_decrit_le_schema_bearer() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            String body = client.send(request, HttpResponse.BodyHandlers.ofString()).body();
            assertThat(body).contains("\"bearer\"").contains("/api/agent/chat")
                    .contains("/api/agent/mcp/servers/{connection}/tools/{tool}");
        }
    }

    @Test
    void assistant_sql_ouvert_au_role_chat_mais_ferme_sans_jeton() throws Exception {
        var unauthenticated = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/agent/kafka/sql/assist"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build();
        var chatRole = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/agent/kafka/sql/assist"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer chat-secret")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(client.send(unauthenticated, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
            // Autorisé par la chaîne de sécurité pour le rôle CHAT : le rejet 400 provient bien de @Valid.
            assertThat(client.send(chatRole, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(400);
        }
    }

    @Test
    void le_relais_des_livrables_s_ouvre_sans_bearer_en_get_seulement() throws Exception {
        // Passé la sécurité, le relais non configuré répond 404 : c'est le ticket, non le bearer,
        // qui décide ici, et un onglet ouvert d'un lien n'en porte pas.
        assertThat(status("/api/agent/ui/audit-reports/1.YQ.c2ln/a/rapport.html", null)).isEqualTo(404);
        var post = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/agent/ui/audit-reports/x/y"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
        }
        // Un chemin qui remonte ou double sa barre est refusé par le pare-feu avant la route (la
        // page d'erreur, protégée, répond 401) : il n'atteint pas le relais, qui aurait dit 404.
        assertThat(status("/api/agent/ui/audit-reports/x/a/%2e%2e/b", null)).isIn(400, 401);
        assertThat(status("/api/agent/ui/audit-reports/x/a//b", null)).isIn(400, 401);
        // Le permitAll est borné à son préfixe : la route voisine reste fermée.
        assertThat(status("/api/agent/ui/actions", null)).isEqualTo(401);
    }

    @Test
    void les_boutons_des_vues_sont_ouverts_au_role_chat_mais_fermes_sans_jeton() throws Exception {
        String body = """
                {"version":"1.0","action":{"name":"refresh","surfaceId":"kex_inconnue","context":{}}}""";
        var unauthenticated = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/agent/ui/actions"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        var chatRole = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/agent/ui/actions"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer chat-secret")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(client.send(unauthenticated, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
            // Passé la sécurité, la vue inconnue répond « expirée » (410), pas un refus de rôle (403).
            HttpResponse<String> answer = client.send(chatRole, HttpResponse.BodyHandlers.ofString());
            assertThat(answer.statusCode()).isEqualTo(410);
            assertThat(answer.body()).contains("Vue expirée");
        }
    }
}
