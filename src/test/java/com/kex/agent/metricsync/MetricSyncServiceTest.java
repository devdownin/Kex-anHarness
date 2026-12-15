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
import com.kex.agent.proposal.ProposalConflictException;
import com.kex.agent.proposal.ProposalForbiddenException;
import com.kex.agent.proposal.ProposalProperties;
import com.kex.agent.proposal.ProposalRepositoryTestSupport;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.proposal.ProposalState;
import com.kex.agent.proposal.SupervisionProposal;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Du manifeste reçu à la métrique vérifiée dans un Explorer factice, avec les pannes qui comptent :
 * Explorer coupé pendant {@code APPLYING}, réponse perdue après application, refus d'une commande.
 */
class MetricSyncServiceTest {

    static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC);
    static final String LAG = "order-service/NFR-LAG-01/prod";
    static final String AGE = "order-service/NFR-AGE-01/prod";

    @TempDir
    Path directory;

    private FakeExplorer explorer;
    private ProposalService proposals;
    private ManifestService manifests;
    private InMemoryManifestStore store;
    private ArchitectureReconciliation architecture;
    private MetricSyncService sync;

    @BeforeEach
    void setUp() throws IOException {
        explorer = new FakeExplorer().start();
        store = new InMemoryManifestStore();
        proposals = new ProposalService(ProposalRepositoryTestSupport.files(MAPPER, directory),
                new ProposalProperties(Map.of("team-orders", List.of("alice")), "/inutilise"), MAPPER, CLOCK);
        manifests = new ManifestService(store, MAPPER, CLOCK,
                event -> architecture.onManifestReceived((ManifestReceivedEvent) event));
        architecture = new ArchitectureReconciliation(manifests, InMemoryArchitectureSnapshotStoreAccess.create(), MAPPER,
                CLOCK, event -> proposals.propose((ArchitectureSnapshotTaken) event));
        sync = service("prod");
    }

    @AfterEach
    void tearDown() {
        explorer.stop();
    }

    private MetricSyncService service(String environment) {
        MetricSyncProperties properties = new MetricSyncProperties(true, explorer.url(), "s3cret", "argos", environment,
                Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofMinutes(10));
        return new MetricSyncService(proposals, store, new ExplorerMetricsClient(properties.explorerUrl(),
                properties.token(), properties.timeout(), MAPPER), properties, MAPPER, CLOCK);
    }

    /** L'exemple d'Argos, avec deux ENF qu'Explorer sait mesurer ; {@code withAge} garde la seconde. */
    static String manifest(String commit, boolean withAge) throws IOException {
        ObjectNode node;
        try (InputStream in = MetricSyncServiceTest.class.getResourceAsStream("/argos/supervision-manifest.json")) {
            node = (ObjectNode) MAPPER.readTree(in);
        }
        ((ObjectNode) node.get("source")).put("commit", commit);
        ArrayNode nfrs = (ArrayNode) node.get("nfrs");
        ObjectNode lag = (ObjectNode) nfrs.get(0);
        lag.put("id", "NFR-LAG-01").put("metric", "consumer_time_lag").put("aggregation", "max").put("unit", "s");
        lag.putObject("threshold").put("comparator", "lte").put("value", 30);
        if (withAge) {
            ObjectNode age = nfrs.addObject().put("id", "NFR-AGE-01").put("type", "kafka").put("scope", "component")
                    .put("metric", "latest_record_age").put("unit", "ms").put("aggregation", "max").put("window", "5m")
                    .put("data_source", "kafka_explorer").put("criticality", "medium");
            age.putObject("threshold").put("comparator", "gte").put("value", 1);
            age.putArray("applies_to").add("staging");
        }
        node.put("content_hash", ManifestHash.contentHash(node));
        return MAPPER.writeValueAsString(node);
    }

    private String approved(String commit, boolean withAge) throws IOException {
        manifests.receive(manifest(commit, withAge), ManifestOrigin.API, null, null, Instant.parse("2026-12-10T09:00:00Z")
                .plusSeconds(commit.hashCode() & 0xff));
        String id = proposals.list(ProposalState.PROPOSED).stream().filter(p -> p.commit().equals(commit))
                .findFirst().orElseThrow().id();
        proposals.approve(id, "alice", false, null);
        return id;
    }

    @Test
    void une_proposition_approuvee_est_appliquee_puis_verifiee() throws IOException {
        String id = approved("c1", true);

        MetricSyncService.Application application = sync.apply(id, "bob");

        assertThat(application.proposal().state()).isEqualTo(ProposalState.VERIFIED);
        assertThat(application.proposal().history()).extracting(SupervisionProposal.Transition::to)
                .containsExactly(ProposalState.PROPOSED, ProposalState.APPROVED, ProposalState.APPLYING,
                        ProposalState.APPLIED, ProposalState.VERIFIED);
        assertThat(application.skipped()).extracting(MetricTranslation.Skipped::nfrId)
                .containsExactly("NFR-CPU-01", "NFR-O2I-01");
        assertThat(explorer.byKey(LAG).path("templateParams").path("topic").asText()).isEqualTo("legacy.payments-confirmed");
        assertThat(explorer.byKey(LAG).path("criticalThreshold").asDouble()).isEqualTo(30_000d);
        assertThat(explorer.byKey(AGE).path("management").path("state").asText()).isEqualTo("NOT_APPLICABLE");
        assertThat(explorer.byKey(AGE).has("criticalThreshold")).isFalse();
        assertThat(explorer.commandIds).containsOnly("argos-" + id);
        assertThat(explorer.authorizations).containsOnly("Bearer s3cret");
        assertThat(sync.drift()).singleElement().extracting(MetricSyncService.DriftReport::status)
                .isEqualTo(MetricSyncService.DriftStatus.CONFORM);
    }

    @Test
    void la_derive_se_lit_en_indicateurs_et_l_inconnu_reste_a_part() throws IOException {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new MetricSyncConfig().argosDriftMetrics(sync, CLOCK).bindTo(registry);
        assertThat(registry.get("kex.argos.drift.check.age").gauge().value()).isNaN();

        sync.apply(approved("c1", true), "bob");
        assertThat(registry.get("kex.argos.drift.components").tag("status", "CONFORM").gauge().value()).isEqualTo(1d);
        assertThat(registry.get("kex.argos.drift.check.age").gauge().value()).isZero();

        explorer.down = true;
        sync.checkDrift();
        assertThat(registry.get("kex.argos.drift.components").tag("status", "UNKNOWN").gauge().value()).isEqualTo(1d);
        assertThat(registry.get("kex.argos.drift.components").tag("status", "CONFORM").gauge().value()).isZero();
    }

    @Test
    void explorer_coupe_pendant_applying_donne_failed_puis_reprise_sans_doublon() throws IOException {
        String id = approved("c1", true);
        explorer.loseNextResponse = true;

        assertThat(sync.apply(id, "bob").proposal().state()).isEqualTo(ProposalState.FAILED);
        assertThat(MetricSyncService.retryable(proposals.find(id).orElseThrow())).isTrue();
        assertThat(explorer.creations).hasValue(2);

        sync.runCycle();

        SupervisionProposal proposal = proposals.find(id).orElseThrow();
        assertThat(proposal.state()).isEqualTo(ProposalState.VERIFIED);
        assertThat(proposal.history().get(proposal.history().size() - 1).actor()).isEqualTo(MetricSyncService.SYSTEM_ACTOR);
        assertThat(explorer.creations).as("le rejeu du même identifiant ne crée rien").hasValue(2);
        assertThat(explorer.metrics).hasSize(2);
        assertThat(explorer.commandIds).containsExactly("argos-" + id, "argos-" + id);
    }

    @Test
    void explorer_injoignable_puis_revenu_est_rattrape_au_cycle() throws IOException {
        String id = approved("c1", true);
        explorer.stop();

        assertThat(sync.apply(id, "bob").proposal().state()).isEqualTo(ProposalState.FAILED);
        assertThat(proposals.find(id).orElseThrow().history()).last()
                .satisfies(t -> assertThat(t.reason()).startsWith(MetricSyncService.RETRYABLE));

        explorer.start();
        sync.runCycle();

        assertThat(proposals.find(id).orElseThrow().state()).isEqualTo(ProposalState.VERIFIED);
        assertThat(explorer.creations).hasValue(2);
    }

    @Test
    void une_application_interrompue_par_un_redemarrage_reprend_en_applying() throws IOException {
        String id = approved("c1", true);
        proposals.transition(id, ProposalState.APPLYING, MetricSyncService.SYSTEM_ACTOR, "avant l'arrêt");

        service("prod").runCycle();

        assertThat(proposals.find(id).orElseThrow().state()).isEqualTo(ProposalState.VERIFIED);
    }

    @Test
    void l_approbateur_n_execute_pas_meme_a_la_reprise() throws IOException {
        String id = approved("c1", true);

        assertThatThrownBy(() -> sync.apply(id, "alice")).isInstanceOf(ProposalForbiddenException.class);
        explorer.down = true;
        sync.apply(id, "bob");
        assertThatThrownBy(() -> sync.apply(id, "alice")).isInstanceOf(ProposalForbiddenException.class);
    }

    @Test
    void un_refus_d_explorer_attend_un_humain() throws IOException {
        String id = approved("c1", true);
        explorer.rejectKey = LAG;

        assertThat(sync.apply(id, "bob").proposal().state()).isEqualTo(ProposalState.FAILED);
        SupervisionProposal failed = proposals.find(id).orElseThrow();
        assertThat(failed.history()).last().satisfies(t -> assertThat(t.reason()).contains(LAG, "topic inconnu"));
        assertThat(MetricSyncService.retryable(failed)).isFalse();

        sync.runCycle();
        assertThat(proposals.find(id).orElseThrow().state()).isEqualTo(ProposalState.FAILED);

        explorer.rejectKey = null;
        assertThat(sync.apply(id, "bob").proposal().state()).isEqualTo(ProposalState.VERIFIED);
    }

    @Test
    void une_proposition_non_approuvee_ne_s_applique_pas() throws IOException {
        manifests.receive(manifest("c1", true), ManifestOrigin.API, null, null, null);
        String id = proposals.list(ProposalState.PROPOSED).get(0).id();

        assertThatThrownBy(() -> sync.apply(id, "bob")).isInstanceOf(ProposalConflictException.class);
        sync.runCycle();
        assertThat(explorer.commandIds).isEmpty();
    }

    @Test
    void une_enf_retiree_est_depreciee_et_l_ancienne_proposition_remplacee() throws IOException {
        String first = approved("c1", true);
        sync.apply(first, "bob");
        String second = approved("c2", false);

        assertThat(sync.apply(second, "bob").proposal().state()).isEqualTo(ProposalState.VERIFIED);

        assertThat(explorer.byKey(AGE).path("management").path("state").asText()).isEqualTo("DEPRECATED");
        assertThat(proposals.find(first).orElseThrow().state()).isEqualTo(ProposalState.SUPERSEDED);
        assertThat(sync.checkDrift()).singleElement().satisfies(r -> {
            assertThat(r.proposalId()).isEqualTo(second);
            assertThat(r.status()).isEqualTo(MetricSyncService.DriftStatus.CONFORM);
        });
    }

    @Test
    void la_derive_est_signalee_et_une_explorer_illisible_ne_prouve_rien() throws IOException {
        String id = approved("c1", true);
        sync.apply(id, "bob");
        ((ObjectNode) explorer.byKey(LAG).get("templateParams")).put("group", "a-la-main");
        ((ObjectNode) explorer.byKey(AGE).get("management")).put("state", "ACTIVE");
        ObjectNode stray = explorer.byKey(LAG).deepCopy();
        ((ObjectNode) stray.get("management")).put("externalKey", "order-service/NFR-OLD-01/prod");
        explorer.metrics.put("stray", stray);
        ObjectNode foreign = stray.deepCopy();
        ((ObjectNode) foreign.get("management")).put("managedBy", "quelqu-un").put("externalKey", "order-service/X/prod");
        explorer.metrics.put("foreign", foreign);

        assertThat(sync.checkDrift()).singleElement().satisfies(r -> {
            assertThat(r.status()).isEqualTo(MetricSyncService.DriftStatus.DRIFTED);
            assertThat(r.findings()).containsExactlyInAnyOrder(
                    LAG + " : group = a-la-main au lieu de order-service",
                    AGE + " en ACTIVE au lieu de NOT_APPLICABLE",
                    "order-service/NFR-OLD-01/prod en ACTIVE alors que le manifeste ne la déclare plus");
        });
        assertThat(proposals.find(id).orElseThrow().state()).as("une dérive est signalée, pas corrigée en silence")
                .isEqualTo(ProposalState.VERIFIED);

        explorer.down = true;
        assertThat(sync.checkDrift()).singleElement().extracting(MetricSyncService.DriftReport::status)
                .isEqualTo(MetricSyncService.DriftStatus.UNKNOWN);
    }

    @Test
    void sans_environnement_la_reconciliation_refuse_de_demarrer() {
        assertThatThrownBy(() -> service(" ")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("kex.agent.argos.sync.environment");
    }

    @Test
    void le_plan_montre_ce_qui_serait_envoye_sans_rien_envoyer() throws IOException {
        String id = approved("c1", true);

        MetricTranslation.Plan plan = sync.plan(id);

        assertThat(plan.commands()).extracting(c -> c.externalKey()).containsExactly(LAG, AGE);
        assertThat(explorer.commandIds).isEmpty();
    }
}
