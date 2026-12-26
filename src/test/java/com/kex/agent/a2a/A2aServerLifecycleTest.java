// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.testsupport.FlywayTestSchema;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cycle de vie des tâches du serveur A2A : une annulation tient face à la fin de l'exécution, une
 * tâche active n'est jamais oubliée, une réponse tronquée ne se dit pas complète, et
 * {@code tasks/resubscribe} suit la tâche jusqu'à son terme.
 */
class A2aServerLifecycleTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
    private static final String TENANT = "team-a";

    private final AgentService agent = mock(AgentService.class);
    private final SupervisionService supervision = mock(SupervisionService.class);

    private A2aServerService service(A2aServerTaskStore store, Clock clock) {
        var serverProps = new A2aServerProperties(true, "Argos Supervisor", "", "https://kex.example.com", 65536, 50,
                Set.of(), Duration.ofMinutes(15));
        var clientProps = new A2aClientProperties("kex-b", Duration.ofSeconds(10), 65536, 2, true, List.of(),
                ".kex/unused.enc", "");
        return new A2aServerService(serverProps, clientProps, agent, supervision, store, clock);
    }

    private A2aServerService service(A2aServerTaskStore store) {
        return service(store, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void annuler_un_message_send_en_cours_l_interrompt_et_l_etat_annule_tient() throws Exception {
        var store = new Recording();
        var server = service(store);
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        when(agent.askReadOnly(anyString(), anyString(), anyString(), any())).thenAnswer(inv -> {
            started.countDown();
            try {
                Thread.sleep(10_000);
            }
            catch (InterruptedException ex) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
            // Le modèle rend quand même une réponse : elle ne doit pas effacer l'annulation.
            return new AgentAnswer("ctx", "réponse tardive", List.of(), null, "stop");
        });

        AtomicReference<A2aTask> returned = new AtomicReference<>();
        AtomicBoolean flagLeftOnThread = new AtomicBoolean(true);
        Thread request = Thread.ofVirtual().start(() -> {
            returned.set(server.handleMessageSend(TENANT, "ops", "diagnostic", null, null, null, null));
            flagLeftOnThread.set(Thread.currentThread().isInterrupted());
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        String taskId = onlyTaskId(server, store);

        var canceled = server.cancelTask(TENANT, "client", taskId);
        request.join(5_000);

        assertThat(canceled).get().extracting(A2aTask::state).isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
        assertThat(interrupted).isTrue();
        assertThat(returned.get().state()).isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
        assertThat(server.getTask(TENANT, taskId)).get().extracting(A2aTask::state)
                .isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
        // Le thread de requête retourne au conteneur sans drapeau d'interruption résiduel.
        assertThat(flagLeftOnThread).isFalse();
    }

    /** Attend que la tâche créée par la requête en cours soit enregistrée, et rend son identifiant. */
    private static String onlyTaskId(A2aServerService server, Recording store) {
        for (int attempt = 0; attempt < 250; attempt++) {
            if (store.lastCreated.get() != null) return store.lastCreated.get();
            sleep(20);
        }
        throw new IllegalStateException("aucune tâche enregistrée");
    }

    /** Le dépôt en mémoire, qui retient l'identifiant de la dernière tâche créée. */
    private static final class Recording implements A2aServerTaskStore {
        private final A2aServerTaskStore delegate = A2aServerTaskStore.inMemory(10);
        private final AtomicReference<String> lastCreated = new AtomicReference<>();

        @Override
        public void create(String tenant, A2aTask task) {
            delegate.create(tenant, task);
            lastCreated.set(task.id());
        }

        @Override
        public A2aTask complete(String tenant, A2aTask task) {
            return delegate.complete(tenant, task);
        }

        @Override
        public java.util.Optional<A2aTask> find(String tenant, String taskId) {
            return delegate.find(tenant, taskId);
        }

        @Override
        public java.util.Optional<A2aTask> cancel(String tenant, String taskId, String at, String reason) {
            return delegate.cancel(tenant, taskId, at, reason);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void une_tache_terminale_ne_change_plus_d_etat_en_memoire_comme_en_base() {
        var memory = A2aServerTaskStore.inMemory(10);
        assertTerminalStatesHold(memory);

        var ds = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).generateUniqueName(true).build();
        try {
            FlywayTestSchema.migrate(ds);
            var jdbc = new JdbcA2aServerTaskStore(new JdbcTemplate(ds), JSON, Clock.fixed(NOW, ZoneOffset.UTC), 10);
            assertTerminalStatesHold(jdbc);
            // Une autre réplique (une autre instance du dépôt) lit l'état retenu.
            var other = new JdbcA2aServerTaskStore(new JdbcTemplate(ds), JSON, Clock.fixed(NOW, ZoneOffset.UTC), 10);
            assertThat(other.find(TENANT, "t-1")).get().extracting(A2aTask::state)
                    .isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
            assertThat(other.find("team-b", "t-1")).isEmpty();
        }
        finally {
            ds.shutdown();
        }
    }

    private static void assertTerminalStatesHold(A2aServerTaskStore store) {
        store.create(TENANT, task("t-1", A2aTaskState.TASK_STATE_WORKING));
        var canceled = store.cancel(TENANT, "t-1", NOW.toString(), "annulée");
        assertThat(canceled).get().extracting(A2aTask::state).isEqualTo(A2aTaskState.TASK_STATE_CANCELED);

        A2aTask kept = store.complete(TENANT, task("t-1", A2aTaskState.TASK_STATE_COMPLETED));
        assertThat(kept.state()).isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
        assertThat(store.cancel(TENANT, "t-1", NOW.toString(), "encore")).get()
                .extracting(A2aTask::statusMessage).isEqualTo("annulée");

        store.create(TENANT, task("t-2", A2aTaskState.TASK_STATE_WORKING));
        assertThat(store.complete(TENANT, task("t-2", A2aTaskState.TASK_STATE_COMPLETED)).state())
                .isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
        assertThat(store.find(TENANT, "t-2")).get().satisfies(t -> {
            assertThat(t.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
            assertThat(t.artifacts()).singleElement().extracting(A2aTask.Artifact::text).isEqualTo("contenu");
        });
    }

    private static A2aTask task(String id, A2aTaskState state) {
        return new A2aTask(id, "ctx", state, "statut", List.of(new A2aTask.Artifact("a", "r", "text/plain", "contenu")),
                NOW.toString(), "kex-b");
    }

    @Test
    void une_tache_active_n_est_jamais_evincee_et_le_plafond_refuse_la_suivante() {
        var memory = A2aServerTaskStore.inMemory(2);
        assertEvictionKeepsActiveTasks(memory);

        var ds = new EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).generateUniqueName(true).build();
        try {
            FlywayTestSchema.migrate(ds);
            assertEvictionKeepsActiveTasks(new JdbcA2aServerTaskStore(new JdbcTemplate(ds), JSON,
                    Clock.fixed(NOW, ZoneOffset.UTC), 2));
        }
        finally {
            ds.shutdown();
        }
    }

    private static void assertEvictionKeepsActiveTasks(A2aServerTaskStore store) {
        store.create(TENANT, task("done", A2aTaskState.TASK_STATE_WORKING));
        store.complete(TENANT, task("done", A2aTaskState.TASK_STATE_COMPLETED));
        store.create(TENANT, task("active-1", A2aTaskState.TASK_STATE_WORKING));
        // Plein : la tâche terminée part, l'active reste.
        store.create(TENANT, task("active-2", A2aTaskState.TASK_STATE_WORKING));
        assertThat(store.find(TENANT, "done")).isEmpty();
        assertThat(store.find(TENANT, "active-1")).isPresent();
        // Plein d'actives : la suivante est refusée plutôt que d'en oublier une.
        assertThatThrownBy(() -> store.create(TENANT, task("active-3", A2aTaskState.TASK_STATE_WORKING)))
                .isInstanceOf(A2aServerBusyException.class);
        assertThat(store.find(TENANT, "active-2")).isPresent();
    }

    @Test
    void une_reponse_coupee_au_plafond_de_jetons_n_est_pas_declaree_complete() {
        var store = A2aServerTaskStore.inMemory(10);
        when(agent.askReadOnly(anyString(), anyString(), anyString(), any()))
                .thenReturn(new AgentAnswer("ctx", "Le lag est de", List.of(), null, "length"));

        A2aTask task = service(store).handleMessageSend(TENANT, "ops", "diagnostic", null, null, null, null);

        assertThat(task.state()).isEqualTo(A2aTaskState.TASK_STATE_FAILED);
        assertThat(task.statusMessage()).contains("plafond de jetons");
        assertThat(task.artifacts()).singleElement().extracting(A2aTask.Artifact::text).isEqualTo("Le lag est de");
    }

    @Test
    void un_flux_annule_coupe_le_modele_et_se_termine_en_canceled() {
        var store = A2aServerTaskStore.inMemory(10);
        var server = service(store);
        Sinks.Many<AgentEvent> model = Sinks.many().unicast().onBackpressureBuffer();
        AtomicBoolean upstreamCanceled = new AtomicBoolean();
        when(agent.streamReadOnly(anyString(), anyString(), anyString(), any()))
                .thenReturn(new AgentStream("ctx", model.asFlux().doOnCancel(() -> upstreamCanceled.set(true))));

        AtomicReference<String> taskId = new AtomicReference<>();
        StepVerifier.create(server.handleMessageStream(TENANT, "ops", "diagnostic", null, null, null, null))
                .assertNext(start -> taskId.set(start.taskId()))
                .then(() -> model.tryEmitNext(new AgentEvent.Token("Le lag ")))
                .assertNext(chunk -> assertThat(chunk.chunk()).isEqualTo("Le lag "))
                .then(() -> server.cancelTask(TENANT, "client", taskId.get()))
                .assertNext(last -> {
                    assertThat(last.terminal()).isTrue();
                    assertThat(last.state()).isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
                })
                .verifyComplete();

        assertThat(upstreamCanceled).isTrue();
        assertThat(store.find(TENANT, taskId.get())).get().extracting(A2aTask::state)
                .isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
    }

    @Test
    void un_flux_tronque_se_termine_en_failed_et_un_client_parti_annule_la_tache() {
        var store = A2aServerTaskStore.inMemory(10);
        var server = service(store);
        when(agent.streamReadOnly(anyString(), anyString(), anyString(), any()))
                .thenReturn(new AgentStream("ctx", Flux.just(new AgentEvent.Token("Le lag"),
                        new AgentEvent.Metadata("max_tokens", null))));

        StepVerifier.create(server.handleMessageStream(TENANT, "ops", "diagnostic", null, null, null, null))
                .expectNextCount(2)
                .assertNext(last -> {
                    assertThat(last.state()).isEqualTo(A2aTaskState.TASK_STATE_FAILED);
                    assertThat(last.chunk()).contains("plafond de jetons");
                })
                .verifyComplete();

        when(agent.streamReadOnly(anyString(), anyString(), anyString(), any()))
                .thenReturn(new AgentStream("ctx", Flux.never()));
        AtomicReference<String> taskId = new AtomicReference<>();
        StepVerifier.create(server.handleMessageStream(TENANT, "ops", "diagnostic", null, null, null, null))
                .assertNext(start -> taskId.set(start.taskId()))
                .thenCancel()
                .verify();
        assertThat(store.find(TENANT, taskId.get())).get().satisfies(t -> {
            assertThat(t.state()).isEqualTo(A2aTaskState.TASK_STATE_CANCELED);
            assertThat(t.statusMessage()).contains("client");
        });
    }

    @Test
    void resubscribe_suit_la_tache_jusqu_a_son_etat_terminal() {
        var store = A2aServerTaskStore.inMemory(10);
        var server = service(store);
        server.resubscribePoll(Duration.ofMillis(20));
        store.create(TENANT, new A2aTask("t-1", "ctx", A2aTaskState.TASK_STATE_WORKING, "en cours", List.of(),
                NOW.toString(), "kex-b"));

        StepVerifier.create(server.resubscribeTask(TENANT, "t-1").orElseThrow())
                .assertNext(first -> {
                    assertThat(first.state()).isEqualTo(A2aTaskState.TASK_STATE_WORKING);
                    assertThat(first.terminal()).isFalse();
                })
                .then(() -> store.complete(TENANT, new A2aTask("t-1", "ctx", A2aTaskState.TASK_STATE_COMPLETED,
                        "terminé", List.of(), NOW.plusSeconds(5).toString(), "kex-b")))
                .assertNext(last -> {
                    assertThat(last.state()).isEqualTo(A2aTaskState.TASK_STATE_COMPLETED);
                    assertThat(last.terminal()).isTrue();
                })
                .expectComplete()
                .verify(Duration.ofSeconds(5));

        StepVerifier.create(server.resubscribeTask(TENANT, "t-1").orElseThrow())
                .expectNextCount(1)
                .verifyComplete();
        assertThat(server.resubscribeTask("team-b", "t-1")).isEmpty();
    }

    @Test
    void une_tache_active_au_dela_du_delai_est_declaree_interrompue() {
        var store = A2aServerTaskStore.inMemory(10);
        store.create(TENANT, new A2aTask("t-1", "ctx", A2aTaskState.TASK_STATE_WORKING, "en cours", List.of(),
                NOW.toString(), "kex-b"));

        assertThat(service(store).getTask(TENANT, "t-1")).get().extracting(A2aTask::state)
                .isEqualTo(A2aTaskState.TASK_STATE_WORKING);
        var later = service(store, Clock.fixed(NOW.plus(Duration.ofMinutes(16)), ZoneId.of("UTC")));
        assertThat(later.getTask(TENANT, "t-1")).get().satisfies(t -> {
            assertThat(t.state()).isEqualTo(A2aTaskState.TASK_STATE_FAILED);
            assertThat(t.statusMessage()).contains("interrompue");
        });
    }

    @Test
    void un_context_id_hors_alphabet_ou_trop_long_est_refuse() {
        var server = service(A2aServerTaskStore.inMemory(10));
        assertThatThrownBy(() -> server.handleMessageSend(TENANT, "ops", "ping", "x".repeat(129), null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> server.handleMessageSend(TENANT, "ops", "ping", "a/../b", null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void une_exception_inattendue_rend_une_erreur_json_rpc_et_pas_une_page_500() {
        var store = mock(A2aServerTaskStore.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("détail interne")).when(store).create(anyString(), any());
        var serverProps = new A2aServerProperties(true, "Argos Supervisor", "", "https://kex.example.com", 65536, 50, Set.of());
        var controller = new A2aServerController(service(store), serverProps);

        Map<String, Object> response = controller.call("""
                {"jsonrpc":"2.0","id":"1","method":"message/send",
                 "params":{"message":{"role":"ROLE_USER","parts":[{"text":"ping"}]}}}""", null, null, null, () -> TENANT);

        assertThat(((Map<?, ?>) response.get("error")).get("code")).isEqualTo(-32603);
        assertThat(response.toString()).doesNotContain("détail interne");
    }
}
