// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.kex.agent.ui.AuditReportProperties;
import com.kex.agent.ui.AuditReportRelay;
import com.kex.agent.ui.AuditReportTickets;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Le relais contre un faux MyArchitec : un vrai serveur HTTP, pour voir ce qui part et ce qui revient. */
class AuditReportRelayControllerTest {

    private static final String TOKEN = "myarchitec-secret";

    private HttpServer upstream;
    private final List<String> seen = new CopyOnWriteArrayList<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/reports/", exchange -> {
            String path = exchange.getRequestURI().getRawPath();
            seen.add(path);
            authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                reply(exchange, 401, "text/plain", "unauthorized");
            }
            else if (path.endsWith("/run%201/audit-dashboard.html")) {
                exchange.getResponseHeaders().add("Set-Cookie", "myarchitec=1");
                reply(exchange, 200, "text/html; charset=utf-8", "<h1>Portail</h1>");
            }
            else if (path.endsWith("/run%201/charts/c.svg")) reply(exchange, 200, "image/svg+xml", "<svg/>");
            else if (path.endsWith("/run%201/gros.bin")) reply(exchange, 200, "application/octet-stream", "x".repeat(200));
            else if (path.endsWith("/run%201/flux.bin")) {
                exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write("y".repeat(200).getBytes(StandardCharsets.UTF_8));
                }
            }
            else if (path.endsWith("/run%201/ailleurs")) {
                exchange.getResponseHeaders().add("Location", "http://evil.example/");
                reply(exchange, 302, "text/plain", "");
            }
            else if (path.endsWith("/run%201/panne")) reply(exchange, 500, "text/plain", "boom");
            else reply(exchange, 404, "text/plain", "absent");
        });
        upstream.start();
    }

    @AfterEach
    void stop() {
        upstream.stop(0);
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, int status, String type, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private AuditReportProperties properties(String token, String url) {
        return new AuditReportProperties("", "/audit-output", url, token, Duration.ofMinutes(5), "cle",
                DataSize.ofBytes(100), Duration.ofSeconds(5));
    }

    private String upstreamUrl() {
        return "http://127.0.0.1:" + upstream.getAddress().getPort() + "/reports/";
    }

    private record Relay(MockMvc mvc, AuditReportTickets tickets) { }

    private Relay relay(String token, String url) {
        AuditReportProperties properties = properties(token, url);
        AuditReportTickets tickets = new AuditReportTickets(properties);
        AuditReportRelayController controller = new AuditReportRelayController(new AuditReportRelay(properties, tickets));
        return new Relay(MockMvcBuilders.standaloneSetup(controller).build(), tickets);
    }

    private Relay relay() {
        return relay(TOKEN, upstreamUrl());
    }

    private static MvcResult fetch(Relay relay, String ticket, String path) throws Exception {
        return relay.mvc().perform(get("/api/agent/ui/audit-reports/" + ticket + "/" + path)).andReturn();
    }

    @Test
    void le_relais_presente_le_jeton_et_sert_le_fichier_en_bac_a_sable() throws Exception {
        Relay relay = relay();
        String ticket = relay.tickets().issue("run 1");

        var response = fetch(relay, ticket, "run 1/audit-dashboard.html").getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo("<h1>Portail</h1>");
        assertThat(response.getContentType()).startsWith("text/html");
        assertThat(response.getHeader("Content-Security-Policy")).isEqualTo("sandbox allow-scripts");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("private, no-store");
        assertThat(response.getHeader("Set-Cookie")).as("seul le type du contenu passe").isNull();
        assertThat(seen).containsExactly("/reports/run%201/audit-dashboard.html");
        assertThat(authorizations).containsExactly("Bearer " + TOKEN);
        // Un chemin relatif du portail passe avec le même ticket.
        assertThat(fetch(relay, ticket, "run 1/charts/c.svg").getResponse().getContentAsString()).isEqualTo("<svg/>");
    }

    @Test
    void hors_du_dossier_signe_ou_en_remontant_rien_ne_part() throws Exception {
        Relay relay = relay();
        String ticket = relay.tickets().issue("run 1");

        assertThat(fetch(relay, ticket, "run 2/audit-dashboard.html").getResponse().getStatus()).isEqualTo(403);
        assertThat(fetch(relay, ticket, "run 1x/a.html").getResponse().getStatus()).isEqualTo(403);
        // « . », « .. » et « // » : le pare-feu de Spring Security les refuse avant la route, et
        // AuditReportRelayTest tient la garde du relais lui-même.
        assertThat(fetch(relay, "1.YQ.c2ln", "run 1/audit-dashboard.html").getResponse().getStatus()).isEqualTo(403);
        assertThat(seen).isEmpty();
    }

    @Test
    void un_lien_expire_dit_quoi_faire() throws Exception {
        AuditReportProperties properties = new AuditReportProperties("", "/audit-output", upstreamUrl(), TOKEN,
                Duration.ofSeconds(1), "cle", null, null);
        AuditReportTickets tickets = new AuditReportTickets(properties,
                java.time.Clock.offset(java.time.Clock.systemUTC(), Duration.ofHours(-1)));
        AuditReportRelayController controller = new AuditReportRelayController(new AuditReportRelay(properties,
                new AuditReportTickets(properties)));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        var response = mvc.perform(get("/api/agent/ui/audit-reports/" + tickets.issue("") + "/a.html")).andReturn()
                .getResponse();

        assertThat(response.getStatus()).isEqualTo(410);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("rouvrez la vue");
        assertThat(seen).isEmpty();
    }

    @Test
    void les_reponses_de_myarchitec_sont_traduites_sans_rien_deviner() throws Exception {
        Relay relay = relay();
        String ticket = relay.tickets().issue("run 1");

        assertThat(fetch(relay, ticket, "run 1/absent.html").getResponse().getStatus()).isEqualTo(404);
        assertThat(fetch(relay, ticket, "run 1/panne").getResponse().getStatus()).isEqualTo(502);
        var redirected = fetch(relay, ticket, "run 1/ailleurs").getResponse();
        assertThat(redirected.getStatus()).as("une redirection n'est pas suivie").isEqualTo(502);
        assertThat(redirected.getHeader("Location")).isNull();
        assertThat(fetch(relay, ticket, "run 1/gros.bin").getResponse().getStatus()).as("au-delà du plafond").isEqualTo(502);
        assertThat(seen).noneMatch(path -> path.contains("evil"));
    }

    @Test
    void un_jeton_refuse_est_une_panne_de_configuration_pas_un_fichier_absent() throws Exception {
        Relay relay = relay("mauvais", upstreamUrl());

        var response = fetch(relay, relay.tickets().issue(""), "a.html").getResponse();

        assertThat(response.getStatus()).isEqualTo(502);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("refusé le jeton");
    }

    @Test
    void un_flux_sans_taille_annoncee_est_coupe_au_plafond() {
        Relay relay = relay();
        String ticket = relay.tickets().issue("run 1");

        assertThatThrownBy(() -> fetch(relay, ticket, "run 1/flux.bin")).hasMessageContaining(
                "Livrable au-delà du plafond du relais (100 octets)");
    }

    @Test
    void sans_relais_configure_ou_myarchitec_injoignable() throws Exception {
        Relay off = relay(TOKEN, "");
        assertThat(fetch(off, off.tickets().issue(""), "a.html").getResponse().getStatus()).isEqualTo(404);

        upstream.stop(0);
        Relay down = relay();
        assertThat(fetch(down, down.tickets().issue(""), "a.html").getResponse().getStatus()).isEqualTo(502);
    }
}
