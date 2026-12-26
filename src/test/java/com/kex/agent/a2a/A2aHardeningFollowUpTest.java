// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.supervision.SupervisionService;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Suite de l'audit A2A : ce que (a), (b) et (c) laissaient ouvert. */
class A2aHardeningFollowUpTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");

    private static A2aEndpointValidator validator(boolean allowPrivate, List<String> allowedHosts,
                                                  A2aEndpointValidator.HostResolver resolver) {
        var props = new A2aClientProperties("kex", Duration.ofSeconds(5), 65536, 1, allowPrivate, allowedHosts,
                ".kex/unused.enc", "");
        return new A2aEndpointValidator(props, resolver);
    }

    private static A2aEndpointValidator.HostResolver resolvesTo(String ip) {
        return host -> new InetAddress[] { InetAddress.getByName(ip) };
    }

    @Test
    void le_reseau_prive_ouvert_ne_donne_pas_acces_aux_metadonnees_du_nuage() {
        assertThatThrownBy(() -> validator(true, List.of(), resolvesTo("169.254.169.254"))
                .validate("http://metadata.internal/latest"))
                .isInstanceOf(A2aSecurityException.class).hasMessageContaining("métadonnées");
        assertThatThrownBy(() -> validator(true, List.of(), resolvesTo("fd00:ec2::254"))
                .validate("http://metadata6.internal/latest"))
                .isInstanceOf(A2aSecurityException.class);

        // Le réseau privé, lui, reste ouvert dans ce mode, et un nom pas encore résolvable aussi.
        assertThat(validator(true, List.of(), resolvesTo("10.0.0.5")).validate("http://forecast:8081")).isNotNull();
        assertThat(validator(true, List.of(), resolvesTo("fd12:3456::1")).validate("http://forecast6:8081")).isNotNull();
        assertThat(validator(true, List.of(), host -> { throw new UnknownHostException(host); })
                .validate("http://pas-encore-la:8081")).isNotNull();
        // Un hôte nommé explicitement reste la décision de l'ADMIN.
        assertThat(validator(true, List.of("metadata.internal"), resolvesTo("169.254.169.254"))
                .validate("http://metadata.internal/latest")).isNotNull();
    }

    @Test
    void un_refus_d_acces_n_ouvre_pas_le_disjoncteur_une_panne_si() throws Exception {
        var status = new int[] { 403 };
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/a2a", exchange -> {
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status[0], body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var props = new A2aClientProperties("kex", Duration.ofSeconds(5), 65536, 2, true, List.of(),
                    ".kex/unused.enc", "");
            var breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                    .slidingWindowSize(2).minimumNumberOfCalls(2).failureRateThreshold(50).build());
            var client = new A2aHttpClient(props, new A2aEndpointValidator(props), breakers, JSON);
            var card = new A2aAgentCard("Peer", "", "1.0",
                    List.of(new A2aAgentCard.InterfaceEndpoint(base + "/a2a", "JSONRPC", "1.0")),
                    new A2aAgentCard.Capabilities(false, false), List.of(), false);
            var agent = new A2aAgentRecord("peer", "Peer", "", base, A2aAgentRecord.Origin.CONFIGURED,
                    A2aAgentRecord.TrustLevel.INTERNAL, true, true, Set.of(), "bad-token", "1.0", card, NOW, "fp", NOW);

            for (int i = 0; i < 4; i++) {
                assertThatThrownBy(() -> client.getTask(agent, "t-1"))
                        .isInstanceOf(A2aSecurityException.class).hasMessageContaining("403");
            }
            status[0] = 503;
            assertThatThrownBy(() -> client.getTask(agent, "t-1")).isInstanceOf(A2aUnavailableException.class);
            assertThatThrownBy(() -> client.getTask(agent, "t-1")).isInstanceOf(A2aUnavailableException.class);
            assertThatThrownBy(() -> client.getTask(agent, "t-1")).hasMessageContaining("Disjoncteur ouvert");
        }
        finally {
            server.stop(0);
        }
    }

    @Test
    void deux_soumissions_simultanees_de_la_meme_cle_rendent_la_gagnante() {
        var store = new FileA2aDelegationRepository(JSON, null);
        // Le dépôt voit d'abord « rien » pour la clé, puis refuse l'insertion : l'autre requête a gagné.
        var racing = new A2aDelegationRepository() {
            boolean first = true;

            @Override
            public List<A2aDelegationRecord> list(String owner) {
                return store.list(owner);
            }

            @Override
            public Optional<A2aDelegationRecord> findById(String owner, String id) {
                return store.findById(owner, id);
            }

            @Override
            public Optional<A2aDelegationRecord> findByIdempotencyKey(String owner, String key) {
                if (first) {
                    first = false;
                    return Optional.empty();
                }
                return store.findByIdempotencyKey(owner, key);
            }

            @Override
            public void create(A2aDelegationRecord record) {
                store.create(new A2aDelegationRecord("winner", record.owner(), record.actor(), record.idempotencyKey(),
                        record.agentId(), null, record.contextId(), null, null, A2aTaskState.TASK_STATE_WORKING,
                        record.inputMessage(), "en cours", List.of(), null, record.delegationContext(),
                        record.expiresAt(), 0, record.createdAt(), record.updatedAt()));
                store.create(record);
            }

            @Override
            public boolean replace(A2aDelegationRecord record, long expectedRevision) {
                return store.replace(record, expectedRevision);
            }
        };
        var props = new A2aClientProperties("kex", Duration.ofSeconds(5), 65536, 2, true, List.of(),
                ".kex/unused.enc", "");
        var registry = registryWith(mock(A2aClient.class), props);
        var lifecycle = new A2aTaskLifecycleService(racing, registry, props, mock(SupervisionService.class),
                Clock.fixed(NOW, ZoneOffset.UTC));

        var result = lifecycle.submit("tenant", "ops", new A2aTaskLifecycleService.SubmitCommand("internal-agent",
                "Analyse", null, "cle-1", true, Duration.ofMinutes(5), null, null, null));

        assertThat(result.id()).isEqualTo("winner");
    }

    private static A2aAgentRegistry registryWith(A2aClient client, A2aClientProperties props) {
        var registry = new A2aAgentRegistry(new EncryptedA2aAgentStore(JSON, props), client,
                new A2aEndpointValidator(props), CircuitBreakerRegistry.ofDefaults(), JSON, Clock.fixed(NOW, ZoneOffset.UTC));
        registry.register("internal-agent", "Interne", "", "http://127.0.0.1:9001", A2aAgentRecord.Origin.CONFIGURED, "");
        registry.approve("internal-agent", A2aAgentRecord.TrustLevel.INTERNAL, Set.of());
        registry.register("partner-agent", "Partenaire", "", "http://127.0.0.1:9002", A2aAgentRecord.Origin.CONFIGURED, "");
        registry.approve("partner-agent", A2aAgentRecord.TrustLevel.LIMITED_EXTERNAL, Set.of("search"));
        return registry;
    }

    @Test
    void les_mesures_d_une_mission_ne_partent_pas_vers_un_agent_a_confiance_limitee() {
        var mcp = mock(McpToolCatalog.class);
        when(mcp.call(eq("kafka-explorer"), eq("kex_consumer_lag"), any())).thenReturn(new McpToolResult(
                "kafka-explorer", "kex_consumer_lag", false, List.of("{\"topic\":\"orders\",\"lag\":4200}"), null));
        var a2a = mock(A2aClient.class);
        List<String> prompts = new CopyOnWriteArrayList<>();
        when(a2a.sendMessage(any(), anyString(), anyString(), any(), any())).thenAnswer(inv -> {
            A2aAgentRecord agent = inv.getArgument(0);
            prompts.add(agent.id() + ":" + inv.getArgument(1));
            return new A2aTask("t", "ctx", A2aTaskState.TASK_STATE_COMPLETED, "ok", List.of(), NOW.toString(), agent.id());
        });
        var props = new A2aClientProperties("kex", Duration.ofSeconds(5), 65536, 2, true, List.of(),
                ".kex/unused.enc", "");
        var registry = registryWith(a2a, props);
        var supervision = mock(SupervisionService.class);
        var lifecycle = new A2aTaskLifecycleService(new FileA2aDelegationRepository(JSON, null), registry, props,
                supervision, Clock.fixed(NOW, ZoneOffset.UTC));
        var orchestrator = new A2aMissionOrchestrator(mcp, registry, lifecycle, props, supervision,
                Clock.fixed(NOW, ZoneOffset.UTC));

        var result = orchestrator.execute("tenant", "ops", new A2aMissionPlan("Diagnostic", A2aMissionPlan.Mode.SEQUENTIAL,
                List.of(
                        new A2aMissionPlan.Step("lag", A2aMissionPlan.StepKind.MCP_TOOL, "kafka-explorer",
                                "kex_consumer_lag", Map.of("topic", "orders"), null, true, Duration.ofSeconds(10)),
                        new A2aMissionPlan.Step("interne", A2aMissionPlan.StepKind.A2A_AGENT, "internal-agent", "",
                                Map.of(), "Analyse le lag", true, Duration.ofMinutes(1)),
                        new A2aMissionPlan.Step("partenaire", A2aMissionPlan.StepKind.A2A_AGENT, "partner-agent", "search",
                                Map.of(), "Cherche des précédents", true, Duration.ofMinutes(1)))));

        assertThat(prompts).anySatisfy(p -> assertThat(p).startsWith("internal-agent:").contains("4200"));
        assertThat(prompts).anySatisfy(p -> assertThat(p).isEqualTo("partner-agent:Cherche des précédents"));
        assertThat(result.outcomes().get(2).detail()).contains("non transmises");
    }

    @Test
    void la_politique_d_admission_est_celle_qu_applique_la_mission() {
        var props = new A2aClientProperties("kex", Duration.ofSeconds(5), 65536, 2, true, List.of(),
                ".kex/unused.enc", "");
        var registry = registryWith(mock(A2aClient.class), props);
        registry.revoke("internal-agent");
        var supervision = mock(SupervisionService.class);
        var orchestrator = new A2aMissionOrchestrator(mock(McpToolCatalog.class), registry,
                new A2aTaskLifecycleService(new FileA2aDelegationRepository(JSON, null), registry, props, supervision,
                        Clock.fixed(NOW, ZoneOffset.UTC)), props, supervision, Clock.fixed(NOW, ZoneOffset.UTC));

        var result = orchestrator.execute("tenant", "ops", new A2aMissionPlan("Diagnostic", A2aMissionPlan.Mode.PARALLEL,
                List.of(
                        new A2aMissionPlan.Step("revoque", A2aMissionPlan.StepKind.A2A_AGENT, "internal-agent", "",
                                Map.of(), "Analyse", false, Duration.ofMinutes(1)),
                        new A2aMissionPlan.Step("hors-liste", A2aMissionPlan.StepKind.A2A_AGENT, "partner-agent", "deploy",
                                Map.of(), "Déploie", false, Duration.ofMinutes(1)))));

        assertThat(result.outcomes()).allSatisfy(o -> assertThat(o.status()).isEqualTo(A2aMissionResult.BranchStatus.DENIED));
        assertThat(result.outcomes().get(0).detail()).contains("non approuvé");
        assertThat(result.outcomes().get(1).detail()).contains("hors liste");
    }

    @Test
    void un_corps_au_dela_de_la_limite_n_est_pas_lu_en_entier() throws Exception {
        var serverProps = new A2aServerProperties(true, "Argos Supervisor", "", "https://kex.example.com", 1024, 10, Set.of());
        var clientProps = new A2aClientProperties("kex-b", Duration.ofSeconds(5), 65536, 1, true, List.of(),
                ".kex/unused.enc", "");
        var service = new A2aServerService(serverProps, clientProps, mock(com.kex.agent.agent.AgentService.class),
                mock(SupervisionService.class), A2aServerTaskStore.inMemory(10), Clock.fixed(NOW, ZoneOffset.UTC));
        var mvc = MockMvcBuilders.standaloneSetup(new A2aServerController(service, serverProps)).build();

        var started = mvc.perform(post("/api/agent/a2a/v1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"method\":\"GetTask\",\"params\":{\"id\":\""
                        + "x".repeat(2000) + "\"}}").principal(() -> "team-a")).andReturn();
        var done = started.getRequest().isAsyncStarted()
                ? mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(started)).andReturn()
                : started;

        assertThat(JSON.readTree(done.getResponse().getContentAsString()).path("error").path("code").asInt())
                .isEqualTo(-32600);
    }
}
