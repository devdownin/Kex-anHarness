// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.nio.file.Path;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.execution.DurableTask;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.testsupport.FlywayTestSchema;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class A2aTaskLifecycleServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant T0 = Instant.parse("2026-11-28T16:45:00Z");

    private static A2aAgentRegistry registryWithAgent(A2aClient client) {
        var props = new A2aClientProperties("kex-a", Duration.ofSeconds(10), 65536, 2,
                true, List.of(), ".kex/unused.enc", "");
        var validator = new A2aEndpointValidator(props);
        var breakers = CircuitBreakerRegistry.ofDefaults();
        var repo = new EncryptedA2aAgentStore(JSON, props);
        var registry = new A2aAgentRegistry(repo, client, validator, breakers, JSON, Clock.fixed(T0, ZoneOffset.UTC));
        registry.register("forecast", "Forecast", "TimesFM", "http://127.0.0.1:8082",
                A2aAgentRecord.Origin.CONFIGURED, "tok");
        registry.approve("forecast", A2aAgentRecord.TrustLevel.INTERNAL, Set.of("lag-forecast"));
        return registry;
    }

    @Test
    void idempotence_cycle_working_input_required_completed_et_mapping_durable_task(@TempDir Path dir) {
        var client = mock(A2aClient.class);
        when(client.sendMessage(any(), eq("Analyse orders"), anyString(), any(), any()))
                .thenReturn(new A2aTask("remote-1", "ctx-1", A2aTaskState.TASK_STATE_WORKING,
                        "Calcul en cours", List.of(), T0.toString(), "forecast"));
        when(client.getTask(any(), eq("remote-1")))
                .thenReturn(new A2aTask("remote-1", "ctx-1", A2aTaskState.TASK_STATE_INPUT_REQUIRED,
                        "Quel horizon ?", List.of(), T0.plusSeconds(5).toString(), "forecast"));
        when(client.sendMessage(any(), eq("6 heures"), eq("ctx-1"), any(), any()))
                .thenReturn(new A2aTask("remote-1", "ctx-1", A2aTaskState.TASK_STATE_COMPLETED,
                        "Saturation peu probable",
                        List.of(new A2aTask.Artifact("a1", "prevision", "text/plain", "Max 800 msg")),
                        T0.plusSeconds(10).toString(), "forecast"));

        Path file = dir.resolve("delegations.json");
        var repo = new FileA2aDelegationRepository(JSON, file);
        var registry = registryWithAgent(client);
        var props = A2aClientProperties.defaults();
        var supervision = mock(SupervisionService.class);
        var lifecycle = new A2aTaskLifecycleService(repo, registry, props, supervision, Clock.fixed(T0, ZoneOffset.UTC));

        var cmd = new A2aTaskLifecycleService.SubmitCommand("forecast", "Analyse orders", "ctx-1",
                "idem-1", false, Duration.ofMinutes(5), "ws-1", "dt-1", null);
        A2aDelegationRecord first = lifecycle.submit("team-a", "alice", cmd);
        A2aDelegationRecord duplicate = lifecycle.submit("team-a", "alice", cmd);

        // Idempotence : un seul appel réseau malgré la double soumission.
        assertThat(duplicate.id()).isEqualTo(first.id());
        assertThat(first.state()).isEqualTo(A2aTaskState.TASK_STATE_WORKING);
        verify(client, times(1)).sendMessage(any(), eq("Analyse orders"), anyString(), any(), any());

        // Polling -> INPUT_REQUIRED
        A2aDelegationRecord needsInput = lifecycle.poll("team-a", first.id());
        assertThat(needsInput.state()).isEqualTo(A2aTaskState.TASK_STATE_INPUT_REQUIRED);
        assertThat(needsInput.kexStatus()).isEqualTo("NEEDS_INPUT");

        // Réponse utilisateur -> COMPLETED + artefact + StepResult DurableTask
        A2aDelegationRecord done = lifecycle.replyInput("team-a", "alice", first.id(), "6 heures");
        assertThat(done.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
        assertThat(done.evidenceHash()).hasSize(64);
        assertThat(done.wrappedUntrustedContent())
                .startsWith("<tool_result tool=\"a2a:forecast\" trust=\"untrusted\">")
                .contains("[prevision] Max 800 msg");

        DurableTask.StepResult step = done.toStepResult("step-forecast");
        assertThat(step.status()).isEqualTo(DurableTask.StepStatus.COMPLETED);
        assertThat(step.evidenceHash()).isEqualTo(done.evidenceHash());

        // Persistance fichier relue après redémarrage.
        var reloaded = new FileA2aDelegationRepository(JSON, file);
        assertThat(reloaded.findById("team-a", first.id())).isPresent();
        assertThat(reloaded.findById("team-b", first.id())).isEmpty();
    }

    @Test
    void expiration_annulation_propagee_et_asynchrone() throws Exception {
        var client = mock(A2aClient.class);
        when(client.sendMessage(any(), anyString(), anyString(), any(), any()))
                .thenReturn(new A2aTask("remote-2", "ctx-2", A2aTaskState.TASK_STATE_WORKING,
                        "En cours", List.of(), T0.toString(), "forecast"));
        when(client.cancelTask(any(), eq("remote-2")))
                .thenReturn(new A2aTask("remote-2", "ctx-2", A2aTaskState.TASK_STATE_CANCELED,
                        "Annulé côté distant", List.of(), T0.plusSeconds(30).toString(), "forecast"));

        AtomicReference<Instant> currentNow = new AtomicReference<>(T0);
        Clock mutableClock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return currentNow.get(); }
        };

        var repo = new FileA2aDelegationRepository(JSON, null);
        var lifecycle = new A2aTaskLifecycleService(repo, registryWithAgent(client),
                A2aClientProperties.defaults(), mock(SupervisionService.class), mutableClock);

        // Exécution asynchrone
        var asyncCmd = new A2aTaskLifecycleService.SubmitCommand("forecast", "Tâche longue", "ctx-2",
                "idem-async", true, Duration.ofSeconds(10), null, null, null);
        A2aDelegationRecord asyncRec = lifecycle.submit("team-a", "alice", asyncCmd);
        long deadline = System.currentTimeMillis() + 3000;
        while (lifecycle.get("team-a", asyncRec.id()).remoteTaskId() == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(lifecycle.get("team-a", asyncRec.id()).remoteTaskId()).isEqualTo("remote-2");

        // Annulation propagée
        A2aDelegationRecord canceled = lifecycle.cancel("team-a", "alice", asyncRec.id());
        assertThat(canceled.state()).isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
        assertThatThrownBy(() -> lifecycle.cancel("team-a", "alice", asyncRec.id()))
                .isInstanceOf(A2aDelegationConflictException.class);

        // Expiration : horloge avancée au-delà du TTL
        var expiring = lifecycle.submit("team-a", "alice", new A2aTaskLifecycleService.SubmitCommand(
                "forecast", "Tâche expirée", "ctx-3", "idem-exp", false, Duration.ofSeconds(5), null, null, null));
        currentNow.set(T0.plusSeconds(30));
        A2aDelegationRecord expired = lifecycle.get("team-a", expiring.id());
        assertThat(expired.state()).isEqualTo(A2aTaskState.TASK_STATE_FAILED);
        assertThat(expired.statusMessage()).contains("expirée");
    }

    @Test
    void depot_jdbc_flyway_v13_et_controleur_isolent_les_locataires_et_idempotence() {
        var ds = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .generateUniqueName(true)
                .build();
        try {
            FlywayTestSchema.migrate(ds);
            var repo = new JdbcA2aDelegationRepository(new JdbcTemplate(ds), JSON);
            var client = mock(A2aClient.class);
            when(client.sendMessage(any(), anyString(), anyString(), any(), any()))
                    .thenReturn(new A2aTask("remote-9", "ctx-9", A2aTaskState.TASK_STATE_COMPLETED,
                            "OK", List.of(), T0.toString(), "forecast"));

            var lifecycle = new A2aTaskLifecycleService(repo, registryWithAgent(client),
                    A2aClientProperties.defaults(), mock(SupervisionService.class), Clock.fixed(T0, ZoneOffset.UTC));
            var controller = new A2aDelegationController(lifecycle);

            Principal teamA = () -> "team-a";
            Principal teamB = () -> "team-b";

            var created = controller.submit(new A2aDelegationController.SubmitDelegationRequest(
                    "forecast", "Vérifie lag", "ctx-9", "idem-jdbc", false, 120L, null, null), teamA);
            assertThat(created.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
            assertThat(controller.list(teamA)).hasSize(1);
            assertThat(controller.list(teamB)).isEmpty();
            assertThatThrownBy(() -> controller.get(created.id(), teamB))
                    .isInstanceOf(UnknownA2aDelegationException.class);

            // Contrainte unique SQL (owner, idempotency_key)
            assertThatThrownBy(() -> repo.create(new A2aDelegationRecord(
                    "other-id", "team-a", "alice", "idem-jdbc", "forecast", null, null, null, null,
                    A2aTaskState.TASK_STATE_SUBMITTED, "dup", "", List.of(), null, null, null, 0, T0, T0)))
                    .isInstanceOf(DuplicateKeyException.class);
        }
        finally {
            ds.shutdown();
        }
    }
}
