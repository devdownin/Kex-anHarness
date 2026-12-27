// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kex.agent.architecture.ArchitectureReconciliation;
import com.kex.agent.architecture.ArchitectureSnapshotTaken;
import com.kex.agent.architecture.InMemoryArchitectureSnapshotStoreAccess;
import com.kex.agent.manifest.InMemoryManifestStore;
import com.kex.agent.manifest.ManifestHash;
import com.kex.agent.manifest.ManifestOrigin;
import com.kex.agent.manifest.ManifestReceivedEvent;
import com.kex.agent.manifest.ManifestService;
import com.kex.agent.proposal.ProposalProperties;
import com.kex.agent.proposal.ProposalRepositoryTestSupport;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.proposal.ProposalState;
import com.kex.agent.proposal.SupervisionProposal;
import com.kex.agent.supervision.MonitoredProcess;
import com.kex.agent.supervision.ProcessObservation;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.supervision.SupervisionTestSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Réconciliation gouvernée des processus issus des propositions ARGOS vers la supervision des
 * processus d'Argos Supervisor, détection de dérive et exposition des indicateurs Prometheus.
 */
class ProcessSyncTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-27T15:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path directory;

    private FakeExplorer explorer;
    private ProposalService proposals;
    private ManifestService manifests;
    private InMemoryManifestStore store;
    private ArchitectureReconciliation architecture;
    private SupervisionService supervision;
    private SimpleMeterRegistry meters;

    @BeforeEach
    void setUp() throws IOException {
        explorer = new FakeExplorer().start();
        store = new InMemoryManifestStore();
        proposals = new ProposalService(ProposalRepositoryTestSupport.files(MAPPER, directory),
                new ProposalProperties(Map.of("team-orders", List.of("alice")), "/inutilise"), MAPPER, CLOCK);
        manifests = new ManifestService(store, MAPPER, CLOCK,
                event -> architecture.onManifestReceived((ManifestReceivedEvent) event));
        architecture = new ArchitectureReconciliation(manifests, InMemoryArchitectureSnapshotStoreAccess.create(),
                MAPPER, CLOCK, event -> proposals.propose((ArchitectureSnapshotTaken) event));
        supervision = SupervisionTestSupport.service(directory.resolve("processes.json"), List.of());
        meters = new SimpleMeterRegistry();
    }

    @AfterEach
    void tearDown() {
        explorer.stop();
    }

    private MetricSyncService syncService(boolean syncProcesses, SupervisionService target) {
        MetricSyncProperties properties = new MetricSyncProperties(true, explorer.url(), "s3cret", "argos", "prod",
                Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofMinutes(10), null, syncProcesses);
        return new MetricSyncService(proposals, store, new ExplorerMetricsClient(properties.explorerUrl(),
                properties.token(), properties.timeout(), MAPPER), properties, MAPPER, CLOCK, target, meters);
    }

    private SupervisionProposal receiveAndApprove(String commit, String extraTopic) throws IOException {
        ObjectNode node;
        try (InputStream in = MetricSyncServiceTest.class.getResourceAsStream("/argos/supervision-manifest.json")) {
            node = (ObjectNode) MAPPER.readTree(in);
        }
        ((ObjectNode) node.get("source")).put("commit", commit);
        ArrayNode nfrs = (ArrayNode) node.get("nfrs");
        ObjectNode lag = (ObjectNode) nfrs.get(0);
        lag.put("id", "NFR-LAG-01").put("metric", "consumer_time_lag").put("aggregation", "max").put("unit", "s");
        lag.putObject("threshold").put("comparator", "lte").put("value", 30);
        if (extraTopic != null) {
            ArrayNode links = (ArrayNode) node.get("flow_links");
            links.addObject()
                    .put("process_id", "order-to-invoice")
                    .put("step_name", "payment-confirmed")
                    .put("step_order", 2)
                    .put("input_topic", extraTopic)
                    .put("business_key_path", "$.orderId");
        }
        node.put("content_hash", ManifestHash.contentHash(node));
        manifests.receive(MAPPER.writeValueAsString(node), ManifestOrigin.API, null, null,
                Instant.parse("2026-12-27T14:00:00Z").plusSeconds(commit.hashCode() & 0xff));
        SupervisionProposal proposal = proposals.list(ProposalState.PROPOSED).stream()
                .filter(p -> p.commit().equals(commit)).findFirst().orElseThrow();
        return proposals.approve(proposal.id(), "alice", false, "Conforme au DEX");
    }

    @Test
    void plan_traduit_les_flow_links_en_processus_avec_topics_physiques_et_sync_desactive_ne_touche_rien() throws Exception {
        SupervisionProposal approved = receiveAndApprove("c111111", "payments.confirmed");
        MetricSyncService syncOff = syncService(false, supervision);

        MetricTranslation.Plan plan = syncOff.plan(approved.id());
        assertThat(plan.processes()).hasSize(1);
        MetricTranslation.PlannedProcess proc = plan.processes().getFirst();
        assertThat(proc.processId()).isEqualTo("order-to-invoice");
        assertThat(proc.topics()).containsExactly("prod.orders.created", "legacy.payments-confirmed");
        assertThat(proc.consumerGroups()).containsExactly("order-service");
        assertThat(proc.businessKey()).isEqualTo("$.orderId");
        assertThat(proc.componentId()).isEqualTo("order-service");

        MetricSyncService.Application applied = syncOff.apply(approved.id(), "bob");
        assertThat(applied.proposal().state()).isEqualTo(ProposalState.VERIFIED);
        assertThat(supervision.processes()).isEmpty();
    }

    @Test
    void reconcilie_met_a_jour_detecte_la_derive_et_expose_les_metriques_prometheus() throws Exception {
        SupervisionProposal v1 = receiveAndApprove("c111111", null);
        MetricSyncService sync = syncService(true, supervision);

        @SuppressWarnings("unchecked")
        ObjectProvider<SupervisionService> supProvider = mock(ObjectProvider.class);
        when(supProvider.getIfAvailable()).thenReturn(supervision);
        new MetricSyncConfig().argosDriftMetrics(sync, supProvider, CLOCK).bindTo(meters);

        MetricSyncService.Application first = sync.apply(v1.id(), "bob");
        assertThat(first.proposal().state()).isEqualTo(ProposalState.VERIFIED);
        assertThat(supervision.processes()).hasSize(1);
        MonitoredProcess created = supervision.processes().getFirst();
        assertThat(created.id()).isEqualTo("order-to-invoice");
        assertThat(created.observation().topics()).containsExactly("prod.orders.created");
        assertThat(created.observation().componentId()).isEqualTo("order-service");
        assertThat(meters.counter("kex.argos.process.reconciliations", "outcome", "created").count()).isEqualTo(1.0);
        assertThat(meters.get("kex.argos.managed.processes").gauge().value()).isEqualTo(1.0);
        assertThat(sync.checkDrift()).singleElement()
                .extracting(MetricSyncService.DriftReport::status)
                .isEqualTo(MetricSyncService.DriftStatus.CONFORM);

        // Nouveau commit ajoutant le topic consommé legacy.payments-confirmed : mise à jour idempotente.
        SupervisionProposal v2 = receiveAndApprove("c222222", "payments.confirmed");
        MetricSyncService.Application second = sync.apply(v2.id(), "bob");
        assertThat(second.proposal().state()).isEqualTo(ProposalState.VERIFIED);
        assertThat(supervision.processes()).singleElement()
                .extracting(p -> p.observation().topics(), p -> p.observation().consumerGroups())
                .containsExactly(List.of("prod.orders.created", "legacy.payments-confirmed"), List.of("order-service"));
        assertThat(meters.counter("kex.argos.process.reconciliations", "outcome", "updated").count()).isEqualTo(1.0);

        // Simule une dérive sur le processus dans Supervisor (topic altéré hors proposition).
        supervision.reconcileProcess(new MonitoredProcess("order-to-invoice", "order-to-invoice", "drift", null, null,
                List.of(), null, new ProcessObservation(List.of("prod.other"), List.of("order-service"),
                        "$.orderId", null, null, "order-service")), "admin");
        List<MetricSyncService.DriftReport> drifted = sync.checkDrift();
        assertThat(drifted).singleElement().satisfies(report -> {
            assertThat(report.status()).isEqualTo(MetricSyncService.DriftStatus.DRIFTED);
            assertThat(report.findings()).anyMatch(f -> f.contains("processus order-to-invoice : topics"));
        });
        assertThat(meters.get("kex.argos.drift.components").tag("status", "DRIFTED").gauge().value()).isEqualTo(1.0);
    }

    @Test
    void refuse_decraser_un_processus_statique_ou_manuel_sans_component_id() throws Exception {
        // Processus créé manuellement sans componentId -> CONFLICT -> FAILED.
        SupervisionTestSupport.createManualProcess(supervision, "order-to-invoice", "Manuel",
                "Saisi en console", "topics [manual.topic]", "admin");
        SupervisionProposal v1 = receiveAndApprove("c333333", null);
        MetricSyncService sync = syncService(true, supervision);

        MetricSyncService.Application applied = sync.apply(v1.id(), "bob");
        assertThat(applied.proposal().state()).isEqualTo(ProposalState.FAILED);
        assertThat(applied.proposal().history().getLast().reason()).contains("Processus Supervisor en conflit");
        assertThat(meters.counter("kex.argos.process.reconciliations", "outcome", "conflict").count()).isEqualTo(1.0);
        // Le processus manuel n'a pas été modifié.
        assertThat(supervision.processes()).singleElement().extracting(MonitoredProcess::name).isEqualTo("Manuel");

        // Même protection pour un processus statique d'application.yml.
        MonitoredProcess staticProc = new MonitoredProcess("order-to-invoice", "Statique", "yml", null, null);
        SupervisionService withStatic = SupervisionTestSupport.service(directory.resolve("static.json"), List.of(staticProc));
        var conflict = withStatic.reconcileProcess(new MonitoredProcess("order-to-invoice", "order-to-invoice",
                "argos", null, null, List.of(), null,
                new ProcessObservation(List.of("prod.orders.created"), List.of(), null, null, null, "order-service")),
                "bob");
        assertThat(conflict.outcome()).isEqualTo(SupervisionService.ProcessReconcileOutcome.CONFLICT);
        assertThat(conflict.reason()).contains("application.yml");
    }
}
