// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentService;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.supervision.SupervisionService;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Les derniers écarts de l'audit A2A : délai d'appel, équité, carte honnête, délégations durables. */
class A2aRemainingGapsTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-12-02T13:00:00Z");
    private static final A2aClientProperties PROPS = new A2aClientProperties("kex", Duration.ofSeconds(30), 65536, 2,
            true, List.of(), ".kex/unused.enc", "", Duration.ofMinutes(10));

    private static A2aAgentRegistry registry(A2aClient client) {
        var registry = new A2aAgentRegistry(new EncryptedA2aAgentStore(JSON, PROPS), client,
                new A2aEndpointValidator(PROPS), CircuitBreakerRegistry.ofDefaults(), JSON, Clock.fixed(NOW, ZoneOffset.UTC));
        registry.register("forecast", "Forecast", "", "http://127.0.0.1:9001", A2aAgentRecord.Origin.CONFIGURED, "");
        registry.approve("forecast", A2aAgentRecord.TrustLevel.INTERNAL, Set.of());
        return registry;
    }

    private static A2aTask done() {
        return new A2aTask("t", "ctx", A2aTaskState.TASK_STATE_COMPLETED, "ok", List.of(), NOW.toString(), "forecast");
    }

    @Test
    void un_envoi_bloquant_attend_jusqu_a_l_echeance_de_la_delegation_dans_les_bornes() {
        var client = mock(A2aClient.class);
        when(client.sendMessage(any(), anyString(), anyString(), any(), any())).thenReturn(done());
        var lifecycle = new A2aTaskLifecycleService(new FileA2aDelegationRepository(JSON, null), registry(client),
                PROPS, mock(SupervisionService.class), Clock.fixed(NOW, ZoneOffset.UTC));
        var timeouts = ArgumentCaptor.forClass(Duration.class);

        for (Duration ttl : List.of(Duration.ofMinutes(5), Duration.ofSeconds(5), Duration.ofHours(2))) {
            lifecycle.submit("tenant", "ops", new A2aTaskLifecycleService.SubmitCommand("forecast", "Analyse", null,
                    null, false, ttl, null, null, null));
        }

        verify(client, org.mockito.Mockito.times(3)).sendMessage(any(), anyString(), anyString(), any(), timeouts.capture());
        // L'échéance de la délégation, bornée par request-timeout (30 s) et stream-timeout (10 min).
        assertThat(timeouts.getAllValues()).containsExactly(Duration.ofMinutes(5), Duration.ofSeconds(30),
                Duration.ofMinutes(10));
    }

    @Test
    void un_locataire_ne_tient_jamais_plus_de_quatre_branches_paralleles() {
        var client = mock(A2aClient.class);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        when(client.sendMessage(any(), anyString(), anyString(), any(), any())).thenAnswer(inv -> {
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            Thread.sleep(50);
            running.decrementAndGet();
            return done();
        });
        var registry = registry(client);
        var supervision = mock(SupervisionService.class);
        var orchestrator = new A2aMissionOrchestrator(mock(McpToolCatalog.class), registry,
                new A2aTaskLifecycleService(new FileA2aDelegationRepository(JSON, null), registry, PROPS, supervision,
                        Clock.fixed(NOW, ZoneOffset.UTC)), PROPS, supervision, Clock.fixed(NOW, ZoneOffset.UTC));
        List<A2aMissionPlan.Step> steps = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            steps.add(new A2aMissionPlan.Step("s" + i, A2aMissionPlan.StepKind.A2A_AGENT, "forecast", "", Map.of(),
                    "Analyse " + i, false, Duration.ofMinutes(1)));
        }

        var result = orchestrator.execute("tenant", "ops", new A2aMissionPlan("Large", A2aMissionPlan.Mode.PARALLEL, steps));

        assertThat(result.verdict()).isEqualTo(A2aMissionResult.Verdict.COMPLETE);
        assertThat(peak.get()).isBetween(2, 4);
    }

    @Test
    void sans_outil_ouvert_la_carte_n_annonce_pas_de_diagnostic() {
        A2aServerService withoutTools = new A2aServerService(
                new A2aServerProperties(true, "Argos Supervisor", "", "https://kex.example.com", 65536, 10, Set.of()), PROPS,
                mock(AgentService.class), mock(SupervisionService.class), A2aServerTaskStore.inMemory(10),
                Clock.fixed(NOW, ZoneOffset.UTC));
        A2aServerService withTools = new A2aServerService(
                new A2aServerProperties(true, "Argos Supervisor", "", "https://kex.example.com", 65536, 10, Set.of("kex_consumer_lag")),
                PROPS, mock(AgentService.class), mock(SupervisionService.class), A2aServerTaskStore.inMemory(10),
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(withoutTools.agentCard().skills()).extracting(A2aAgentCard.Skill::id).containsExactly("kex-conversation");
        assertThat(withoutTools.agentCard().skills().getFirst().description()).contains("aucun outil");
        assertThat(withTools.agentCard().skills()).extracting(A2aAgentCard.Skill::id)
                .containsExactly("kex-diagnose", "kex-supervision-overview");
    }

    @Test
    void une_delegation_survit_au_redemarrage_quand_un_chemin_est_configure(@TempDir Path dir) throws Exception {
        var client = mock(A2aClient.class);
        when(client.sendMessage(any(), anyString(), anyString(), any(), any())).thenReturn(done());
        var props = new A2aClientProperties("kex", Duration.ofSeconds(30), 65536, 2, true, List.of(),
                ".kex/unused.enc", "", Duration.ofMinutes(10), dir.resolve("a2a-delegations.json").toString());
        var config = new A2aConfig();
        var first = config.fileA2aDelegationRepository(props);
        var lifecycle = new A2aTaskLifecycleService(first, registry(client), props, mock(SupervisionService.class),
                Clock.fixed(NOW, ZoneOffset.UTC));
        var created = lifecycle.submit("tenant", "ops", new A2aTaskLifecycleService.SubmitCommand("forecast",
                "Analyse", null, "cle-durable", false, Duration.ofMinutes(5), null, null, null));

        var reloaded = config.fileA2aDelegationRepository(props);

        assertThat(reloaded.findByIdempotencyKey("tenant", "cle-durable")).get()
                .satisfies(r -> {
                    assertThat(r.id()).isEqualTo(created.id());
                    assertThat(r.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
                });
    }
}
