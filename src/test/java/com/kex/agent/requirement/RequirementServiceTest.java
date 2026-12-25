// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kex.agent.manifest.ManifestStore;
import com.kex.agent.manifest.ReceivedManifest;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.proposal.ProposalState;
import com.kex.agent.proposal.SupervisionProposal;
import com.kex.agent.requirement.RequirementReading.Status;
import com.kex.agent.supervision.LocalCycleLock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class RequirementServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant T0 = Instant.parse("2026-12-25T10:00:00Z");

    private final AtomicReference<Instant> now = new AtomicReference<>(T0);
    private final List<SupervisionProposal> known = new ArrayList<>();
    private final ProposalService proposals = mock(ProposalService.class);
    private final ManifestStore manifests = mock(ManifestStore.class);
    private FakePrometheus prometheus;
    private RequirementService service;

    @BeforeEach
    void setUp() throws IOException {
        prometheus = new FakePrometheus().start();
        when(proposals.list(any())).thenAnswer(call -> List.copyOf(known));
        service = service("prod");
    }

    @AfterEach
    void tearDown() {
        prometheus.stop();
    }

    private RequirementService service(String environment) {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(call -> now.get());
        PrometheusProperties properties = new PrometheusProperties(true, prometheus.url(), "", environment, "job", null,
                null, Duration.ofSeconds(2), Duration.ofMinutes(1));
        return new RequirementService(proposals, manifests, new PrometheusClient(properties.url(), properties.token(),
                properties.timeout(), MAPPER), properties, MAPPER, clock, java.util.function.UnaryOperator.identity());
    }

    private static ObjectNode nfr(String id, String metric, String unit, String aggregation, String comparator, double value) {
        ObjectNode nfr = MAPPER.createObjectNode().put("id", id).put("metric", metric).put("unit", unit)
                .put("aggregation", aggregation).put("window", "5m").put("data_source", "prometheus").put("criticality", "high");
        nfr.putObject("threshold").put("comparator", comparator).put("value", value);
        return nfr;
    }

    private void contract(String component, String commit, ProposalState state, String approvedBy, Instant at, ObjectNode... nfrs) {
        known.add(new SupervisionProposal(component + commit, component, commit, "sha256:x", "team", "s", null, state, 1, at,
                approvedBy, List.of()));
        ObjectNode document = MAPPER.createObjectNode();
        ArrayNode list = document.putArray("nfrs");
        for (ObjectNode nfr : nfrs) {
            list.add(nfr);
        }
        ReceivedManifest manifest = mock(ReceivedManifest.class);
        when(manifest.document()).thenReturn(document.toString());
        when(manifests.find(component, commit)).thenReturn(Optional.of(manifest));
    }

    private RequirementReading only() {
        List<RequirementReading> readings = service.check();
        assertThat(readings).hasSize(1);
        return readings.get(0);
    }

    @Test
    void le_seuil_se_compare_dans_l_unite_de_l_exigence() {
        contract("orders", "c1", ProposalState.VERIFIED, "alice", T0, nfr("LAT", "http_latency", "ms", "p95", "lte", 500));
        prometheus.value = query -> "0.4";
        RequirementReading held = only();
        assertThat(held.status()).isEqualTo(Status.CONFORM);
        assertThat(held.value()).isEqualTo(400d);
        assertThat(held.reason()).isNull();
        assertThat(held.query()).contains("histogram_quantile(0.95").contains("job=\"orders\"");

        now.set(T0.plusSeconds(60));
        prometheus.value = query -> "0.6";
        assertThat(only().status()).isEqualTo(Status.BREACHED);
        now.set(T0.plusSeconds(120));
        RequirementReading still = only();
        assertThat(still.since()).as("depuis quand, pas à quand le dernier contrôle").isEqualTo(T0.plusSeconds(60));
        assertThat(still.checkedAt()).isEqualTo(T0.plusSeconds(120));
    }

    @Test
    void les_quatre_comparateurs_jugent_la_borne() {
        prometheus.value = query -> "5";
        for (String comparator : List.of("lt", "lte", "gt", "gte")) {
            contract("c-" + comparator, "c1", ProposalState.VERIFIED, "alice", T0,
                    nfr("N", "db_pool_pending", "count", "max", comparator, 5));
        }
        assertThat(service.check()).extracting(RequirementReading::comparator, RequirementReading::status).containsExactly(
                tuple("gt", Status.BREACHED), tuple("gte", Status.CONFORM),
                tuple("lt", Status.BREACHED), tuple("lte", Status.CONFORM));
    }

    @Test
    void sans_mesure_il_n_y_a_ni_conformite_ni_zero() {
        contract("orders", "c1", ProposalState.VERIFIED, "alice", T0, nfr("ERR", "http_error_rate", "ratio", "ratio", "lte", 0.01));
        RequirementReading absent = only();
        assertThat(absent.status()).isEqualTo(Status.INCONCLUSIVE);
        assertThat(absent.value()).isNull();
        assertThat(absent.reason()).contains("aucune mesure");

        prometheus.status = 500;
        RequirementReading unreachable = only();
        assertThat(unreachable.status()).isEqualTo(Status.UNKNOWN);
        assertThat(unreachable.value()).isNull();
    }

    @Test
    void sous_le_plancher_de_couverture_rien_n_est_prouve() {
        ObjectNode floored = nfr("ERR", "http_error_rate", "%", "ratio", "lte", 1);
        floored.putObject("min_coverage").put("min_messages", 100);
        contract("orders", "c1", ProposalState.VERIFIED, "alice", T0, floored);
        prometheus.value = query -> query.contains("increase") ? "12" : "0.5";
        RequirementReading few = only();
        assertThat(few.status()).isEqualTo(Status.INCONCLUSIVE);
        assertThat(few.value()).isEqualTo(50d);
        assertThat(few.reason()).contains("12").contains("100");

        prometheus.value = query -> query.contains("increase") ? "100" : "0.5";
        assertThat(only().status()).isEqualTo(Status.BREACHED);
    }

    @Test
    void une_exigence_intraduisible_se_dit_sans_interroger_prometheus() {
        ObjectNode keys = nfr("A", "http_error_rate", "ratio", "ratio", "lte", 1);
        keys.putObject("min_coverage").put("min_keys", 5);
        ObjectNode messages = nfr("B", "heap_usage", "ratio", "max", "lte", 1);
        messages.putObject("min_coverage").put("min_messages", 5);
        ObjectNode threshold = nfr("C", "heap_usage", "ratio", "max", "autour", 1);
        contract("orders", "c1", ProposalState.VERIFIED, "alice", T0, keys, messages, threshold,
                nfr("D", "promql_libre", "ratio", "max", "lte", 1));
        assertThat(service.check()).hasSize(4).allSatisfy(r -> {
            assertThat(r.status()).isEqualTo(Status.UNSUPPORTED);
            assertThat(r.reason()).isNotBlank();
        });
        assertThat(prometheus.queries).isEmpty();
    }

    @Test
    void seul_un_contrat_approuve_est_controle_et_un_manifeste_en_attente_ne_l_eteint_pas() {
        contract("orders", "c1", ProposalState.VERIFIED, "alice", T0, nfr("VIEUX", "cpu_usage", "ratio", "avg", "lte", 1));
        contract("orders", "c2", ProposalState.SUPERSEDED, "alice", T0.plusSeconds(10), nfr("ACTUEL", "cpu_usage", "ratio", "avg", "lte", 1));
        contract("orders", "c3", ProposalState.PROPOSED, null, T0.plusSeconds(20), nfr("ATTENTE", "cpu_usage", "ratio", "avg", "lte", 1));
        contract("billing", "c1", ProposalState.REJECTED, null, T0, nfr("REFUSE", "cpu_usage", "ratio", "avg", "lte", 1));
        assertThat(service.check()).extracting(RequirementReading::nfrId).containsExactly("ACTUEL");
    }

    @Test
    void les_autres_sources_et_environnements_ne_sont_pas_lus() {
        ObjectNode staging = nfr("STAGING", "cpu_usage", "ratio", "avg", "lte", 1);
        staging.putArray("applies_to").add("staging");
        ObjectNode prod = nfr("PROD", "cpu_usage", "ratio", "avg", "lte", 1);
        prod.putArray("applies_to").add("staging").add("prod");
        contract("orders", "c1", ProposalState.VERIFIED, "alice", T0, staging, prod,
                nfr("KAFKA", "consumer_time_lag", "s", "max", "lte", 1).put("data_source", "kafka_explorer"));
        assertThat(service.check()).extracting(RequirementReading::nfrId).containsExactly("PROD");
    }

    @Test
    void un_manifeste_introuvable_n_arrete_pas_les_autres() {
        contract("orders", "c1", ProposalState.VERIFIED, "alice", T0, nfr("N", "cpu_usage", "ratio", "avg", "lte", 1));
        contract("billing", "c1", ProposalState.VERIFIED, "alice", T0, nfr("N", "cpu_usage", "ratio", "avg", "lte", 1));
        when(manifests.find("billing", "c1")).thenReturn(Optional.empty());
        assertThat(service.check()).extracting(RequirementReading::componentId).containsExactly("orders");
    }

    @Test
    void l_environnement_est_obligatoire() {
        assertThatThrownBy(() -> service(" ")).hasMessageContaining("environment est obligatoire");
    }

    @Test
    void le_cycle_controle_et_les_verdicts_se_lisent_et_se_comptent() throws Exception {
        contract("orders", "c1", ProposalState.VERIFIED, "alice", T0, nfr("CPU", "cpu_usage", "%", "avg", "lte", 80));
        prometheus.value = query -> "0.9";
        LocalCycleLock lock = new LocalCycleLock();
        RequirementScheduler scheduler = new RequirementScheduler(service, lock);
        lock.acquire();
        scheduler.tick();
        assertThat(service.readings()).as("verrou pris : le contrôle attend son tour").isEmpty();
        lock.release();
        scheduler.tick();
        assertThat(lock.acquire()).as("le verrou est rendu").isTrue();

        MockMvcBuilders.standaloneSetup(new RequirementController(service)).build()
                .perform(get("/api/agent/supervision/requirements"))
                .andExpect(jsonPath("$[0].nfrId").value("CPU")).andExpect(jsonPath("$[0].status").value("BREACHED"))
                .andExpect(jsonPath("$[0].value").value(90.0));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new RequirementConfig().argosRequirementMetrics(service).bindTo(registry);
        assertThat(registry.get("kex.argos.requirements").tag("status", "BREACHED").gauge().value()).isEqualTo(1);
        assertThat(registry.get("kex.argos.requirements").tag("status", "CONFORM").gauge().value()).isZero();
    }

    @Test
    void un_cycle_en_erreur_rend_son_verrou() {
        when(proposals.list(any())).thenThrow(new IllegalStateException("base éteinte"));
        LocalCycleLock lock = new LocalCycleLock();
        new RequirementScheduler(service, lock).tick();
        assertThat(lock.acquire()).isTrue();
    }
}
