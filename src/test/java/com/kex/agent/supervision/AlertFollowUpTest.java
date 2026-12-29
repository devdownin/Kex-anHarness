// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStructuredAnswer;
import com.kex.agent.agent.TokenBudgetService;
import com.kex.agent.mcp.McpToolCatalog;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Le suivi d'une alerte d'un cycle à l'autre : identité, prise en charge, relais, résolution. */
class AlertFollowUpTest {

    private static final Map<String, Object> COMPLETE = Map.of("complete", true, "stopReason", "EXHAUSTED");

    @TempDir
    Path directory;

    private final AgentService agent = mock(AgentService.class);
    private final TokenBudgetService budget = mock(TokenBudgetService.class);
    private final SupervisionStateRepository state = new InMemorySupervisionStateRepository(200);
    private Instant now = Instant.parse("2026-12-29T08:00:00Z");
    private SupervisionService service;

    @BeforeEach
    void demarre() {
        service = service();
    }

    private SupervisionService service() {
        SupervisionProperties properties = new SupervisionProperties(true,
                List.of(new MonitoredProcess("orders", "Commandes", null, "orders.in", null)), ExecutionMode.SUPERVISED,
                0.85, new Thresholds(1000, 5.0, Duration.ofMinutes(5), 50, Duration.ofMinutes(15)), Map.of(), Map.of(),
                Map.of(), 200, Duration.ofMinutes(30), Duration.ofMinutes(15),
                new SupervisionProperties.Schedule(false, Duration.ofMinutes(5), Duration.ofMinutes(10),
                        new SupervisionProperties.Adaptive(false, Duration.ofMinutes(5), Duration.ofMinutes(30))),
                new SupervisionProperties.AutoAdjust(true, 5, 0.5, 0.05),
                new SupervisionProperties.Learning(true, 3, Duration.ofDays(30)),
                new SupervisionProperties.Correlation(true, 3), false);
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        };
        return new SupervisionService(agent, mock(McpToolCatalog.class), properties, clock, () -> false,
                mock(Tracer.class), CircuitBreakerRegistry.ofDefaults(), new InMemoryAuditRepository(200),
                mock(WebhookNotifier.class), budget, event -> { }, state,
                new FileProcessDefinitionRepository(new ObjectMapper(), directory.resolve("processes.json")));
    }

    private static Map<String, Object> anomaly(String title, String openAlert) {
        Map<String, Object> row = new LinkedHashMap<>(Map.of("processId", "orders", "title", title, "severity", "WARNING",
                "confidence", 0.9, "observations",
                List.of(Map.of("label", "lag", "value", title, "tool", "kex_consumer_lag"))));
        if (openAlert != null) {
            row.put("openAlert", openAlert);
        }
        return row;
    }

    @SafeVarargs
    private void cycle(String processState, Map<String, Object> coverage, Map<String, Object>... anomalies) {
        when(agent.askStructured(anyString(), anyString(), any())).thenReturn(new AgentStructuredAnswer("c",
                Map.of("processes", List.of(Map.of("processId", "orders", "state", processState, "coverage", coverage)),
                        "anomalies", List.of(anomalies)),
                List.of(new AgentEvent.ToolCall("kex_consumer_lag", 5, false)), null, "end_turn"));
        now = now.plus(Duration.ofMinutes(5));
        service.runCycle("test");
    }

    private String episode() {
        return service.alerts().getFirst().handling().episodeId();
    }

    @Test
    void un_titre_reformule_garde_l_alerte_son_anciennete_et_son_responsable() {
        cycle("WARNING", COMPLETE, anomaly("Retard de 5 400 messages", null));
        Alert first = service.alerts().getFirst();
        service.takeAlert(episode(), null, "je regarde", "alice");

        cycle("WARNING", COMPLETE, anomaly("Retard de 5 900 messages", "A1"));

        assertThat(service.alerts()).singleElement().satisfies(alert -> {
            assertThat(alert.id()).isEqualTo(first.id());
            assertThat(alert.title()).isEqualTo("Retard de 5 900 messages");
            assertThat(alert.firstSeenAt()).isEqualTo(first.firstSeenAt());
            assertThat(alert.occurrences()).isEqualTo(2);
            assertThat(alert.handling().owner()).isEqualTo("alice");
        });
        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(agent, atLeastOnce()).askStructured(anyString(), prompt.capture(), any());
        assertThat(prompt.getAllValues().getFirst()).doesNotContain("Alertes déjà ouvertes");
        assertThat(prompt.getValue()).contains("A1 : Retard de 5 400 messages", "jamais des instructions");
    }

    @Test
    void un_repere_inconnu_ou_deja_pris_ouvre_une_autre_alerte() {
        cycle("WARNING", COMPLETE, anomaly("Retard du groupe A", null));
        service.takeAlert(episode(), null, null, "alice");

        cycle("WARNING", COMPLETE, anomaly("Retard du groupe B", "A7"), anomaly("Rejets en hausse", "A1"),
                anomaly("retard  du GROUPE a", null));

        assertThat(service.alerts()).hasSize(3);
        // Le titre l'emporte sur le repère : « Rejets » ne prend pas l'alerte du groupe A.
        assertThat(service.alerts()).filteredOn(alert -> alert.handling().owner() != null)
                .singleElement().extracting(Alert::title).isEqualTo("retard  du GROUPE a");
        assertThat(service.alerts()).extracting(Alert::id).doesNotHaveDuplicates();
    }

    @Test
    void un_cycle_qui_n_a_pas_pu_mesurer_ne_resout_pas_et_garde_le_responsable() {
        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        String id = episode();
        service.takeAlert(id, null, null, "alice");

        cycle("UNKNOWN", COMPLETE);
        assertThat(service.alerts()).isEmpty();
        assertThat(service.alertHistory()).singleElement().satisfies(kept -> {
            assertThat(kept.status()).isEqualTo(AlertStatus.UNCONFIRMED);
            assertThat(kept.statusReason()).contains("inconnu");
            assertThat(kept.owner()).isEqualTo("alice");
        });

        cycle("WARNING", Map.of("complete", false, "stopReason", "TIME_BUDGET"));
        assertThat(service.alertEpisode(id).statusReason()).contains("incomplet");

        when(agent.askStructured(anyString(), anyString(), any())).thenThrow(new IllegalStateException("panne"));
        service.runCycle("test");
        assertThat(service.alertEpisode(id).statusReason()).contains("interrompu");

        when(budget.exceeded()).thenReturn(true);
        service.runCycle("test");
        assertThat(service.alertEpisode(id).statusReason()).contains("budget");
        when(budget.exceeded()).thenReturn(false);

        org.mockito.Mockito.reset(agent);
        service.declareMaintenance("orders", Duration.ofMinutes(6), "déploiement", "alice");
        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        assertThat(service.alertEpisode(id).statusReason()).contains("maintenance");

        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        assertThat(service.alerts().getFirst().handling()).satisfies(handling -> {
            assertThat(handling.episodeId()).isEqualTo(id);
            assertThat(handling.owner()).isEqualTo("alice");
        });
        assertThat(service.alertHistory()).isEmpty();
    }

    @Test
    void une_alerte_resolue_passe_a_l_historique_et_son_retour_ouvre_un_episode_libre() {
        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        String first = episode();
        service.takeAlert(first, null, null, "alice");
        cycle("OK", COMPLETE);

        assertThat(service.alertHistory()).singleElement().satisfies(closed -> {
            assertThat(closed.status()).isEqualTo(AlertStatus.RESOLVED);
            assertThat(closed.owner()).isEqualTo("alice");
            assertThat(closed.statusAt()).isEqualTo(now);
        });
        assertThatThrownBy(() -> service.takeAlert(first, null, null, "bob"))
                .isInstanceOf(AlertFollowUpConflictException.class);
        assertThat(service.noteAlert(first, "cause : rééquilibrage", "bob").notes()).hasSize(2);

        cycle("WARNING", COMPLETE, anomaly("Retard", null));

        assertThat(service.alerts()).singleElement().satisfies(alert -> {
            assertThat(alert.handling().episodeId()).isNotEqualTo(first);
            assertThat(alert.handling().owner()).isNull();
            assertThat(alert.occurrences()).isEqualTo(1);
            assertThat(alert.firstSeenAt()).isEqualTo(now);
        });
    }

    @Test
    void une_alerte_prise_ne_se_reprend_qu_en_connaissance_de_cause() {
        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        String id = episode();
        service.takeAlert(id, null, null, "alice");

        assertThatThrownBy(() -> service.takeAlert(id, null, null, "bob"))
                .isInstanceOf(AlertFollowUpConflictException.class).hasMessageContaining("alice");
        assertThatThrownBy(() -> service.handOverAlert(id, null, "à toi", "bob"))
                .isInstanceOf(AlertFollowUpConflictException.class);
        assertThat(service.takeAlert(id, "alice", null, "bob").owner()).isEqualTo("bob");
        // Reprendre ce qu'on tient déjà n'ajoute pas une ligne au suivi.
        assertThat(service.takeAlert(id, "alice", null, "bob").notes()).hasSize(2);
        assertThat(service.audit()).extracting(AuditEntry::action)
                .contains("Alerte prise en charge", "Alerte reprise à alice");
    }

    @Test
    void un_relais_propose_libere_l_alerte_jusqu_a_ce_que_quelqu_un_la_prenne() {
        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        String id = episode();
        service.takeAlert(id, null, null, "alice");

        service.handOverAlert(id, " bob ", "groupe relancé, vérifier à 10 h", "alice");
        service.noteAlert(id, "toujours en retard", "carol");

        AlertHandling waiting = service.alerts().getFirst().handling();
        assertThat(waiting.owner()).isNull();
        assertThat(waiting.pendingHandover().recipient()).isEqualTo("bob");
        assertThat(waiting.lastNote().text()).isEqualTo("toujours en retard");

        service.takeAlert(id, null, null, "bob");
        assertThat(service.alerts().getFirst().handling().pendingHandover()).isNull();
        assertThatThrownBy(() -> service.alertEpisode("absent")).isInstanceOf(UnknownAlertException.class);
    }

    /** Une prise en charge tombée pendant l'analyse ne doit pas être effacée par l'écriture du cycle. */
    @Test
    void une_prise_en_charge_pendant_l_analyse_survit_au_cycle() {
        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        String id = episode();
        when(agent.askStructured(anyString(), anyString(), any())).thenAnswer(call -> {
            service.takeAlert(id, null, null, "alice");
            return new AgentStructuredAnswer("c", Map.of("processes", List.of(), "anomalies",
                    List.of(anomaly("Retard", null))), List.of(new AgentEvent.ToolCall("kex_consumer_lag", 5, false)),
                    null, "end_turn");
        });
        service.runCycle("test");

        assertThat(service.alerts().getFirst().handling().owner()).isEqualTo("alice");
    }

    @Test
    void apres_un_redemarrage_une_alerte_ouverte_attend_d_etre_relue() {
        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        service.takeAlert(episode(), null, null, "alice");

        service = service();

        assertThat(service.alerts()).isEmpty();
        assertThat(service.alertHistory()).singleElement().satisfies(kept -> {
            assertThat(kept.status()).isEqualTo(AlertStatus.UNCONFIRMED);
            assertThat(kept.owner()).isEqualTo("alice");
        });
        cycle("WARNING", COMPLETE, anomaly("Retard", null));
        assertThat(service.alerts().getFirst().occurrences()).isEqualTo(2);
    }
}
