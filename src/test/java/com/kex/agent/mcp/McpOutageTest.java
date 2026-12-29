// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Une connexion en panne : sa cause est nommée, et elle ne fait pas attendre les autres.
 *
 * <p>Les causes se vérifient contre de vrais transports, dans les deux époques du protocole : c'est la
 * chaîne d'exceptions du SDK qui les porte, et un mock ne ferait que confirmer ce qu'on croit d'elle.
 */
class McpOutageTest {

    @ParameterizedTest
    @ValueSource(strings = {"LEGACY", "MODERN"})
    void un_jeton_refuse_est_nomme(String protocol) throws Exception {
        try (FakeMcpServer server = new FakeMcpServer(); McpToolCatalog catalog = catalog(Duration.ofSeconds(5))) {
            assertThat(testMessage(catalog, protocol, server.port(), "/mcp", "mauvais"))
                    .isEqualTo(McpOutage.Cause.UNAUTHORIZED.label());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"LEGACY", "MODERN"})
    void un_chemin_sans_service_mcp_est_nomme(String protocol) throws Exception {
        try (FakeMcpServer server = new FakeMcpServer(); McpToolCatalog catalog = catalog(Duration.ofSeconds(5))) {
            assertThat(testMessage(catalog, protocol, server.port(), "/ailleurs", FakeMcpServer.TOKEN))
                    .isEqualTo(McpOutage.Cause.NOT_FOUND.label());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"LEGACY", "MODERN"})
    void une_adresse_ou_personne_n_ecoute_est_nommee(String protocol) throws Exception {
        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        try (McpToolCatalog catalog = catalog(Duration.ofSeconds(5))) {
            assertThat(testMessage(catalog, protocol, port, "/mcp", "x")).isEqualTo(McpOutage.Cause.UNREACHABLE.label());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"LEGACY", "MODERN"})
    void un_serveur_qui_accepte_sans_repondre_est_nomme(String protocol) throws Exception {
        // La file d'attente du noyau accepte la connexion ; personne n'y répond jamais.
        try (ServerSocket mute = new ServerSocket(0); McpToolCatalog catalog = catalog(Duration.ofMillis(500))) {
            assertThat(testMessage(catalog, protocol, mute.getLocalPort(), "/mcp", "x"))
                    .isEqualTo(McpOutage.Cause.NO_RESPONSE.label());
        }
    }

    @Test
    void un_serveur_muet_n_est_attendu_que_le_delai_accorde_puis_revient_de_lui_meme() {
        CountDownLatch answers = new CountDownLatch(1);
        AtomicBoolean ready = new AtomicBoolean();
        AtomicInteger handshakes = new AtomicInteger();
        McpSyncClient mute = client("muet");
        when(mute.isInitialized()).thenAnswer(call -> ready.get());
        when(mute.initialize()).thenAnswer(call -> {
            handshakes.incrementAndGet();
            answers.await();
            ready.set(true);
            return null;
        });
        McpSyncClient refused = client("refuse");
        when(refused.initialize()).thenThrow(new IllegalStateException("non"));

        try (McpToolCatalog catalog = catalog(List.of(mute, refused), Duration.ofMillis(200))) {
            long started = System.nanoTime();
            catalog.initializePending();
            catalog.initializePending();
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));

            assertThat(catalog.outages()).extracting(McpOutage::connection, McpOutage::cause).containsExactlyInAnyOrder(
                    org.assertj.core.groups.Tuple.tuple("muet", McpOutage.Cause.NO_RESPONSE),
                    org.assertj.core.groups.Tuple.tuple("refuse", McpOutage.Cause.FAILED));
            assertThat(handshakes).as("une seule poignée de main à la fois").hasValue(1);
            assertThatThrownBy(() -> catalog.call("muet", "outil", Map.of()))
                    .isInstanceOf(McpServerUnavailableException.class)
                    .hasMessageContaining(McpOutage.Cause.NO_RESPONSE.label());

            answers.countDown();
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(catalog.outages()).extracting(McpOutage::connection).containsExactly("refuse"));
            assertThat(catalog.isReady("muet")).isTrue();
        }
        finally {
            answers.countDown();
        }
    }

    @Test
    void la_liste_des_serveurs_dit_pourquoi_une_connexion_manque_et_depuis_quand() {
        McpSyncClient refused = client("explorer");
        when(refused.initialize()).thenThrow(new IllegalStateException(new java.net.ConnectException()));
        try (McpToolCatalog catalog = catalog(List.of(refused), Duration.ofSeconds(5))) {
            McpOutage first = catalog.servers().getFirst().outage();
            McpOutage second = catalog.servers().getFirst().outage();
            assertThat(first.cause()).isEqualTo(McpOutage.Cause.UNREACHABLE);
            assertThat(second.since()).as("la panne dure depuis son premier échec").isEqualTo(first.since());
        }
    }

    @Test
    void un_listing_refuse_sur_une_connexion_ouverte_est_une_panne_puis_s_efface() {
        McpSyncClient client = client("explorer");
        when(client.isInitialized()).thenReturn(true);
        when(client.listTools()).thenThrow(new IllegalStateException(new java.util.concurrent.TimeoutException()))
                .thenReturn(new McpSchema.ListToolsResult(List.of(), null));
        try (McpToolCatalog catalog = catalog(List.of(client), Duration.ofSeconds(5))) {
            assertThat(catalog.servers().getFirst().outage().cause()).isEqualTo(McpOutage.Cause.NO_RESPONSE);
            assertThat(catalog.servers().getFirst().outage()).isNull();
        }
    }

    @Test
    void un_disjoncteur_ouvert_est_une_panne_meme_si_la_connexion_est_etablie() {
        McpSyncClient healthy = client("explorer");
        when(healthy.isInitialized()).thenReturn(true);
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        try (McpToolCatalog catalog = catalog(List.of(healthy), Duration.ofSeconds(5), breakers)) {
            assertThat(catalog.outages()).isEmpty();
            breakers.circuitBreaker(McpToolCatalog.circuitBreakerName("explorer")).transitionToOpenState();
            assertThat(catalog.outages()).singleElement().extracting(McpOutage::cause)
                    .isEqualTo(McpOutage.Cause.SUSPENDED);
        }
    }

    private static String testMessage(McpToolCatalog catalog, String protocol, int port, String endpoint, String token) {
        McpConnectionTestResult result = catalog.test(new McpServerRegistration("essai", "HTTP",
                "http://127.0.0.1:" + port, endpoint, token, Map.of(), null, List.of(), Map.of(), true, Set.of(),
                Map.of(), protocol));
        assertThat(result.success()).isFalse();
        return result.message();
    }

    private static McpSyncClient client(String connection) {
        McpSyncClient client = mock(McpSyncClient.class);
        when(client.getClientInfo()).thenReturn(new McpSchema.Implementation("kex-agent - " + connection, "1"));
        when(client.listTools()).thenReturn(new McpSchema.ListToolsResult(List.of(), null));
        when(client.listTools(any())).thenReturn(new McpSchema.ListToolsResult(List.of(), null));
        return client;
    }

    private static McpToolCatalog catalog(Duration requestTimeout) {
        return new McpToolCatalog(List.of(), ObservationRegistry.NOOP, CircuitBreakerRegistry.ofDefaults(), retries(),
                new SimpleMeterRegistry(), new ObjectMapper(),
                new McpRuntimeProperties(".kex/inutilise", "", requestTimeout, 50, List.of()));
    }

    private static McpToolCatalog catalog(List<McpSyncClient> clients, Duration connectWait) {
        return catalog(clients, connectWait, CircuitBreakerRegistry.ofDefaults());
    }

    private static McpToolCatalog catalog(List<McpSyncClient> clients, Duration connectWait,
                                          CircuitBreakerRegistry breakers) {
        return new McpToolCatalog(clients, ObservationRegistry.NOOP, breakers, retries(), new SimpleMeterRegistry(),
                new ObjectMapper(), new McpRuntimeProperties(".kex/inutilise", "", Duration.ofSeconds(30), 50,
                        List.of(), null, connectWait));
    }

    private static RetryRegistry retries() {
        RetryRegistry registry = RetryRegistry.ofDefaults();
        registry.retry("mcp-tool", RetryConfig.custom().maxAttempts(1).build());
        return registry;
    }
}
