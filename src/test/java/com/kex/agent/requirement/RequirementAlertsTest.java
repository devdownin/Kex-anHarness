// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.investigation.AlertCorrelator;
import com.kex.agent.investigation.AlertIntake;
import com.kex.agent.investigation.FileInvestigationRepository;
import com.kex.agent.investigation.HypothesisEngine;
import com.kex.agent.investigation.Investigation;
import com.kex.agent.investigation.InvestigationBudget;
import com.kex.agent.investigation.InvestigationEngine;
import com.kex.agent.investigation.InvestigationRunner;
import com.kex.agent.investigation.InvestigationState;
import com.kex.agent.requirement.RequirementReading.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

class RequirementAlertsTest {

    private static final Instant T0 = Instant.parse("2026-12-25T10:00:00Z");
    private static final String TENANT = "equipe";

    @TempDir
    Path directory;

    private final List<String> sent = new ArrayList<>();
    private String failure;
    private InvestigationEngine engine;
    private RequirementAlerts alerts;

    @BeforeEach
    void setUp() {
        engine = new InvestigationEngine(new FileInvestigationRepository(new ObjectMapper(), directory),
                new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT, Set.of(), Clock.systemUTC());
        engine.correlator(new AlertCorrelator(null, Duration.ofMinutes(15), null));
        alerts = alerts();
    }

    /** Une instance neuve sur le même dépôt : un redémarrage, ou une seconde réplique. */
    private RequirementAlerts alerts() {
        return new RequirementAlerts(new AlertIntake(engine, provider(null), Runnable::run), (subject, body) -> {
            if (failure != null) {
                return Optional.of(failure);
            }
            sent.add(subject + "\n" + body);
            return Optional.empty();
        }, new RequirementAlertProperties(true, 3, TENANT, false, Duration.ofHours(6)), "prod");
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<InvestigationRunner> provider(InvestigationRunner runner) {
        ObjectProvider<InvestigationRunner> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(runner);
        return provider;
    }

    private static RequirementReading reading(String nfr, Status status) {
        Double value = status == Status.BREACHED ? Double.valueOf(620) : status == Status.CONFORM ? Double.valueOf(120) : null;
        return new RequirementReading("orders", "c1", nfr, "http_latency", "p95", "5m", "ms", "lte", 500d, "high", status, value,
                null, "histogram_quantile(…)", T0, T0, null);
    }

    private static String follow(RequirementAlerts alerts, Status... statuses) {
        String investigation = null;
        for (Status status : statuses) {
            investigation = alerts.follow(List.of(reading("LAT", status))).getFirst().investigation();
        }
        return investigation;
    }

    private List<Investigation> investigations() {
        return engine.list(TENANT);
    }

    @Test
    void trois_depassements_de_suite_ouvrent_une_investigation_et_previennent_une_fois() {
        assertThat(follow(alerts, Status.BREACHED, Status.BREACHED)).isNull();
        assertThat(sent).isEmpty();

        String id = follow(alerts, Status.BREACHED, Status.BREACHED, Status.BREACHED);
        assertThat(investigations()).singleElement().satisfies(investigation -> {
            assertThat(investigation.id()).isEqualTo(id);
            assertThat(investigation.alert()).containsEntry("alert_name", "Exigence LAT non tenue").containsEntry("source", "argos")
                    .containsEntry("prometheus_query", "histogram_quantile(…)").containsEntry("contract_commit", "c1");
        });
        assertThat(sent).singleElement().asString().contains("Exigence non tenue : orders / LAT (prod)")
                .contains("620.0 ms, attendu lte 500.0 ms").contains(id);
    }

    @Test
    void un_controle_tenu_ou_sans_mesure_rompt_la_suite() {
        follow(alerts, Status.BREACHED, Status.BREACHED, Status.CONFORM, Status.BREACHED, Status.BREACHED, Status.UNKNOWN,
                Status.BREACHED, Status.BREACHED);
        assertThat(investigations()).isEmpty();
    }

    @Test
    void une_absence_de_mesure_n_alerte_pas_et_ne_leve_pas_l_alerte() {
        follow(alerts, Status.UNKNOWN, Status.UNKNOWN, Status.UNKNOWN, Status.INCONCLUSIVE, Status.INCONCLUSIVE, Status.INCONCLUSIVE);
        assertThat(investigations()).isEmpty();

        String id = follow(alerts, Status.BREACHED, Status.BREACHED, Status.BREACHED);
        assertThat(follow(alerts, Status.UNKNOWN, Status.UNKNOWN, Status.UNKNOWN, Status.UNKNOWN)).isEqualTo(id);
        assertThat(sent).hasSize(1);
        assertThat(investigations().getFirst().state()).isEqualTo(InvestigationState.INGESTED);
    }

    @Test
    void de_nouveau_tenue_l_exigence_annule_l_investigation_non_commencee_et_le_dit() {
        follow(alerts, Status.BREACHED, Status.BREACHED, Status.BREACHED);
        assertThat(follow(alerts, Status.CONFORM, Status.CONFORM)).as("pas encore").isNotNull();
        assertThat(follow(alerts, Status.CONFORM)).isNull();
        assertThat(investigations().getFirst().state()).isEqualTo(InvestigationState.CANCELLED);
        assertThat(sent).hasSize(2).last().asString().startsWith("Exigence de nouveau tenue : orders / LAT");

        follow(alerts, Status.BREACHED, Status.BREACHED, Status.BREACHED);
        assertThat(investigations()).as("un nouveau dépassement est un nouvel incident").hasSize(2);
        assertThat(sent).hasSize(3);
    }

    @Test
    void apres_un_redemarrage_l_investigation_n_est_pas_doublee_ni_annoncee_deux_fois() {
        String id = follow(alerts, Status.BREACHED, Status.BREACHED, Status.BREACHED);
        assertThat(follow(alerts(), Status.BREACHED, Status.BREACHED, Status.BREACHED)).isEqualTo(id);
        assertThat(investigations()).hasSize(1);
        assertThat(sent).hasSize(1);
    }

    @Test
    void deux_exigences_du_meme_composant_partagent_l_investigation() {
        for (int i = 0; i < 3; i++) {
            alerts.follow(List.of(reading("LAT", Status.BREACHED), reading("ERR", Status.BREACHED)));
        }
        assertThat(investigations()).singleElement()
                .satisfies(investigation -> assertThat(investigation.signals()).hasSize(1));
        assertThat(sent).as("chaque exigence est annoncée").hasSize(2);
    }

    @Test
    void une_notification_en_echec_est_retentee_tant_que_l_exigence_est_rompue() {
        failure = "webhook injoignable";
        follow(alerts, Status.BREACHED, Status.BREACHED, Status.BREACHED, Status.BREACHED);
        assertThat(sent).isEmpty();
        failure = null;
        follow(alerts, Status.CONFORM);
        assertThat(sent).as("une exigence tenue n'est pas annoncée rompue").isEmpty();
        follow(alerts, Status.BREACHED, Status.BREACHED);
        assertThat(sent).hasSize(1);
    }

    @Test
    void un_moteur_en_panne_n_arrete_pas_le_controle_et_l_alerte_est_retentee() {
        engine = spy(engine);
        doThrow(new IllegalStateException("base éteinte")).doCallRealMethod()
                .when(engine).ingest(anyString(), anyString(), anyString(), anyMap(), anyMap());
        alerts = alerts();
        assertThat(follow(alerts, Status.BREACHED, Status.BREACHED, Status.BREACHED)).isNull();
        assertThat(follow(alerts, Status.BREACHED)).isNotNull();
        assertThat(sent).hasSize(1);
    }

    @Test
    void la_boucle_ne_part_seule_que_si_on_l_allume_et_pas_deux_fois_dans_la_fenetre() {
        InvestigationRunner runner = mock(InvestigationRunner.class);
        List<String> runs = new ArrayList<>();
        when(runner.run(any(), any())).thenAnswer(call -> {
            runs.add(call.getArgument(1));
            return null;
        });
        RequirementAlerts auto = new RequirementAlerts(new AlertIntake(engine, provider(runner), Runnable::run),
                (subject, body) -> Optional.empty(),
                new RequirementAlertProperties(true, 1, TENANT, true, Duration.ofHours(6)), "prod");
        String first = follow(auto, Status.BREACHED);
        assertThat(runs).containsExactly(first);
        follow(auto, Status.CONFORM, Status.BREACHED);
        assertThat(investigations()).hasSize(2);
        assertThat(runs).as("le modèle n'est pas rappelé pour la même exigence").hasSize(1);
    }

    @Test
    void la_configuration_incoherente_est_refusee() {
        assertThatThrownBy(() -> new RequirementAlertProperties(true, 0, "t", false, Duration.ZERO)).hasMessageContaining("after");
        assertThatThrownBy(() -> new RequirementAlertProperties(true, 1, " ", false, Duration.ZERO)).hasMessageContaining("tenant");
        assertThatThrownBy(() -> new RequirementAlertProperties(true, 1, "t", false, Duration.ofHours(-1)))
                .hasMessageContaining("cooldown");
        assertThatThrownBy(() -> new RequirementConfig().requirementAlerts(noIntake(), null,
                new RequirementAlertProperties(true, 1, "t", false, Duration.ZERO), null))
                .hasMessageContaining("kex.agent.investigation.enabled");
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<AlertIntake> noIntake() {
        ObjectProvider<AlertIntake> provider = mock(ObjectProvider.class);
        doReturn(null).when(provider).getIfAvailable();
        return provider;
    }
}
