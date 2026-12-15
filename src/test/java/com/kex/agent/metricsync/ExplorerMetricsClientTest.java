// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.kafka.MetricReconciliationContract.Request;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Ce qui se reprend seul (panne, point d'entrée éteint) et ce qui attend un humain (refus). */
class ExplorerMetricsClientTest {

    private HttpServer server;

    private ExplorerMetricsClient answering(int status, String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return new ExplorerMetricsClient("http://127.0.0.1:" + server.getAddress().getPort() + "/", "",
                Duration.ofSeconds(2), new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    private static final Request REQUEST = new Request("argos", List.of());

    @Test
    void point_d_entree_eteint_ou_panne_se_reprennent() throws Exception {
        assertThatThrownBy(() -> answering(404, "").reconcile("c", REQUEST))
                .isInstanceOf(ExplorerMetricsClient.Unavailable.class).hasMessageContaining("metric-reconciliation");
        server.stop(0);
        assertThatThrownBy(() -> answering(500, "boom").reconcile("c", REQUEST))
                .isInstanceOf(ExplorerMetricsClient.Unavailable.class);
        server.stop(0);
        assertThatThrownBy(() -> answering(200, "pas du json").reconcile("c", REQUEST))
                .isInstanceOf(ExplorerMetricsClient.Unavailable.class);
    }

    @Test
    void un_refus_n_est_pas_une_panne() throws Exception {
        assertThatThrownBy(() -> answering(400, "{\"error\":\"managedBy\"}").reconcile("c", REQUEST))
                .isInstanceOf(ExplorerMetricsClient.Refused.class).hasMessageContaining("400");
    }

    @Test
    void une_liste_illisible_n_est_pas_une_liste_vide() throws Exception {
        assertThatThrownBy(() -> answering(200, "{}").metrics()).isInstanceOf(ExplorerMetricsClient.Unavailable.class);
        server.stop(0);
        assertThatThrownBy(() -> answering(401, "").metrics()).isInstanceOf(ExplorerMetricsClient.Unavailable.class);
        server.stop(0);
        assertThatThrownBy(() -> answering(200, "{").metrics()).isInstanceOf(ExplorerMetricsClient.Unavailable.class);
    }

    @Test
    void un_jeton_fourni_est_relu_a_chaque_requete() throws Exception {
        List<String> seen = new java.util.ArrayList<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            seen.add(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = "[]".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        java.util.concurrent.atomic.AtomicInteger issued = new java.util.concurrent.atomic.AtomicInteger();
        var client = new ExplorerMetricsClient("http://127.0.0.1:" + server.getAddress().getPort(),
                () -> "jeton-" + issued.incrementAndGet(), Duration.ofSeconds(2), new ObjectMapper());

        client.metrics();
        client.metrics();

        org.assertj.core.api.Assertions.assertThat(seen).containsExactly("Bearer jeton-1", "Bearer jeton-2");
    }

    @Test
    void un_jeton_non_obtenu_est_une_panne_qui_se_reprend() throws Exception {
        answering(200, "[]");
        var client = new ExplorerMetricsClient("http://127.0.0.1:" + server.getAddress().getPort(),
                () -> {
                    throw new IllegalStateException("Jeton MCP non obtenu");
                }, Duration.ofSeconds(2), new ObjectMapper());

        assertThatThrownBy(client::metrics).isInstanceOf(ExplorerMetricsClient.Unavailable.class)
                .hasMessageContaining("jeton d'accès à Explorer non obtenu");
        assertThatThrownBy(() -> client.reconcile("c", REQUEST)).isInstanceOf(ExplorerMetricsClient.Unavailable.class);
    }

    @Test
    void jeton_statique_et_client_credentials_sont_exclusifs() {
        var credentials = new com.kex.agent.config.McpAuthProperties.ClientCredentials(
                "http://keycloak/token", "kex", "secret", "mcp.admin");
        assertThatThrownBy(() -> new MetricSyncProperties(true, "http://e", "statique", "argos", "prod",
                Duration.ofSeconds(1), Duration.ofMinutes(1), Duration.ofMinutes(2), credentials))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("exclusifs");
        assertThatThrownBy(() -> new MetricSyncProperties(true, "http://e", "", "argos", "prod",
                Duration.ofSeconds(1), Duration.ofMinutes(1), Duration.ofMinutes(2),
                new com.kex.agent.config.McpAuthProperties.ClientCredentials(" ", "kex", "s", null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("token-uri");
        org.assertj.core.api.Assertions.assertThat(new MetricSyncProperties(true, "http://e", "", "argos", "prod",
                Duration.ofSeconds(1), Duration.ofMinutes(1), Duration.ofMinutes(2), credentials).clientCredentials())
                .isEqualTo(credentials);
    }
}
