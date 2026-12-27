// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La console est servie sans jeton — sinon le navigateur ne peut pas la charger pour en demander
 * un — mais son ouverture ne doit déborder sur aucune route qui agit.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"kex.agent.api-key=secret", "kex.agent.rate-limit.enabled=false"})
@ActiveProfiles("test")
class ConsoleTest {

    @LocalServerPort
    int port;

    @Test
    void sert_la_console_sans_jeton() throws Exception {
        HttpResponse<String> response = get("/");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("Argos Supervisor").contains("Control Center")
                .contains("assets/console.js");
    }

    /** Un `unsafe-inline` ajouté pour faire passer un style rouvrirait la porte que cette politique ferme. */
    @Test
    void la_console_n_accepte_que_ses_propres_fichiers() throws Exception {
        for (String path : List.of("/", "/app", "/app/index.html", "/assets/console.js", "/api/agent/whoami")) {
            assertThat(get(path).headers().firstValue("Content-Security-Policy")).as(path).hasValueSatisfying(policy ->
                    assertThat(policy).contains("script-src 'self';", "style-src 'self';", "frame-ancestors 'none'")
                            .doesNotContain("unsafe", "*", "data:"));
        }
        assertThat(get("/swagger-ui/index.html").headers().firstValue("Content-Security-Policy"))
                .as("Swagger UI pose ses styles en ligne").isEmpty();

        // Ce que la politique bloquerait sans rien dire d'autre qu'une ligne dans la console du navigateur.
        assertThat(get("/").body() + get("/app").body()).doesNotContain("<style", " style=", " onclick=");
        try (var assets = java.nio.file.Files.list(java.nio.file.Path.of("src/main/resources/static/assets"))) {
            for (var file : assets.filter(path -> path.toString().endsWith(".js")).toList()) {
                assertThat(java.nio.file.Files.readString(file)).as(file.toString())
                        .doesNotContain("createElement('style')", "setAttribute('style'", "eval(", "new Function(");
            }
        }
    }

    @Test
    void sert_l_espace_utilisateur_sans_ouvrir_l_api() throws Exception {
        for (String path : List.of("/app", "/app/", "/app/index.html")) {
            HttpResponse<String> response = get(path);
            assertThat(response.statusCode()).as(path).isEqualTo(200);
            assertThat(response.body()).contains("Espace utilisateur").contains("user-workspace.js");
        }
        assertThat(get("/api/agent/skills/available").statusCode()).isEqualTo(401);
        assertThat(get("/assets/user-workspace.js").statusCode()).isEqualTo(200);
        assertThat(get("/assets/user-workspace.css").statusCode()).isEqualTo(200);
    }

    @Test
    void sert_les_ressources_de_la_console_sans_jeton() throws Exception {
        // Les modules sont importés les uns par les autres : un seul 404 casse toute la console.
        for (String asset : List.of("forecasts.js", "console.js", "core.js", "supervision.js", "tools.js", "chat.js",
                "kafka.js", "kafka-sql-assist.js", "kafka-sql-assist-view.js", "memory.js", "llm.js",
                "amis.js", "amis-model.js",
                "console.css", "brand/supervisor.svg", "brand/supervisor-dark.svg", "brand/supervisor-180.png")) {
            assertThat(get("/assets/" + asset).statusCode()).as(asset).isEqualTo(200);
        }
    }

    /** no-store faisait retélécharger toute la console à chaque ouverture. */
    @Test
    void les_ressources_se_revalident_par_etag_et_se_compressent() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
        URI uri = URI.create("http://localhost:" + port + "/assets/supervision.js");
        HttpResponse<byte[]> first = client.send(HttpRequest.newBuilder(uri).header("Accept-Encoding", "gzip").build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.headers().firstValue("Cache-Control")).hasValue("no-cache");
        assertThat(first.headers().firstValue("Content-Encoding")).hasValue("gzip");
        String etag = first.headers().firstValue("ETag").orElseThrow();

        HttpResponse<String> again = client.send(HttpRequest.newBuilder(uri).header("If-None-Match", etag).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(again.statusCode()).isEqualTo(304);
        assertThat(again.body()).isEmpty();
        }
    }

    /** Un flux SSE compressé ou mis en tampon n'arriverait qu'à la fin de la réponse. */
    @Test
    void l_api_ne_porte_pas_l_etag_de_la_console() throws Exception {
        HttpResponse<String> response = get("/actuator/health");
        assertThat(response.headers().firstValue("ETag")).isEmpty();
    }

    @Test
    void la_console_n_ouvre_pas_l_api() throws Exception {
        // Le joker /assets/** ne doit pas se propager : l'API reste fermée et le POST aussi.
        assertThat(get("/api/agent/mcp/servers").statusCode()).isEqualTo(401);
        assertThat(get("/actuator/prometheus").statusCode()).isEqualTo(401);

        HttpRequest post = HttpRequest.newBuilder(URI.create(base() + "/assets/console.js"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            // permitAll est restreint au GET : un POST sur les mêmes chemins reste authentifié.
            assertThat(client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
        }
    }

    @Test
    void la_console_appelle_les_routes_qu_elle_declare() throws Exception {
        // Attrape une divergence entre les chemins codés dans la console et les contrôleurs, que
        // ni le compilateur ni le test de la spécification ne voient.
        String modules = get("/assets/console.js").body() + get("/assets/chat.js").body()
                + get("/assets/tools.js").body() + get("/assets/supervision.js").body()
                + get("/assets/kafka.js").body() + get("/assets/kafka-sql-assist.js").body()
                + get("/assets/llm.js").body() + get("/assets/amis.js").body();
        assertThat(modules)
                .contains("/api/agent/chat/stream")
                .contains("/api/agent/conversations/")
                .contains("/api/agent/mcp/servers")
                .contains("/api/agent/supervision")
                .contains("/api/v1/monitoring/sources")
                .contains("/api/v1/monitoring/alerts")
                .contains("/api/v1/monitoring/quarantine")
                .contains("/api/v1/monitoring/replay-jobs")
                .contains("/api/v1/monitoring/parsers")
                .contains("/propose-mapping");

        // Les vues de supervision et les routes du contrôleur doivent citer les mêmes segments.
        for (String route : List.of("/overview", "/status", "/cycles", "/decisions", "/policy",
                "/audit", "/processes", "/alerts", "/performance")) {
            assertThat(modules).as(route).contains(route);
        }
        // La mise en pause et la reprise partagent un gabarit : c'est le segment qui est cité.
        assertThat(modules).contains("'resume'").contains("'pause'");
        // La vue technique s'adresse à son propre contrôleur.
        assertThat(modules).contains("/api/agent/kafka").contains("/topics").contains("/api/agent/kafka/sql/assist");
        // La configuration du modèle aussi, catalogue de la passerelle compris.
        assertThat(modules).contains("/api/agent/llm").contains("/api/agent/llm/models");
    }

    private String base() {
        return "http://localhost:" + port;
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + path)).build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
