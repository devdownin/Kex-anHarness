// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.architecture.ArchitectureReconciliation;
import com.kex.agent.architecture.ArchitectureSnapshotTaken;
import com.kex.agent.architecture.InMemoryArchitectureSnapshotStoreAccess;
import com.kex.agent.manifest.InMemoryManifestStore;
import com.kex.agent.manifest.ManifestOrigin;
import com.kex.agent.manifest.ManifestReceivedEvent;
import com.kex.agent.manifest.ManifestService;
import com.kex.agent.manifest.ManifestServiceTestSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/** Les indicateurs suivent la vraie chaîne d'événements, de la réception à la vérification. */
class ArgosMetricsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    @TempDir
    Path directory;

    /** Une horloge qu'on avance, pour que les délais mesurés soient connus d'avance. */
    static final class StepClock extends Clock {
        Instant now = Instant.parse("2026-12-10T10:00:00Z");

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
    }

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final StepClock clock = new StepClock();
    private ArgosMetrics metrics;
    private ArchitectureReconciliation architecture;

    private double gauge(String name, String tag, String value) {
        return registry.get(name).tag(tag, value).gauge().value();
    }

    @Test
    void fraicheur_delais_et_reussite_suivent_la_chaine() throws Exception {
        InMemoryManifestStore store = new InMemoryManifestStore();
        ProposalService proposals = new ProposalService(new FileProposalRepository(MAPPER, directory),
                new ProposalProperties(Map.of("team-orders", List.of("alice")), "/inutilise"), MAPPER, clock,
                event -> metrics.onTransition((ProposalTransitioned) event));
        metrics = new ArgosMetrics(registry, store, proposals, clock);
        ManifestService manifests = new ManifestService(store, MAPPER, clock, event -> {
            metrics.onManifestReceived((ManifestReceivedEvent) event);
            architecture.onManifestReceived((ManifestReceivedEvent) event);
        });
        architecture = new ArchitectureReconciliation(manifests, InMemoryArchitectureSnapshotStoreAccess.create(), MAPPER,
                clock, event -> proposals.propose((ArchitectureSnapshotTaken) event));

        assertThat(registry.get("kex.argos.manifest.last.received.age").gauge().value())
                .as("sans manifeste, la fraîcheur est inconnue, pas nulle").isNaN();

        manifests.receive(ManifestServiceTestSupport.manifest("c1"), ManifestOrigin.API, null, null,
                clock.now.minusSeconds(30));
        String id = ProposalService.idOf("order-service", "c1");
        assertThat(registry.get("kex.argos.manifest.delivery.delay").timer().totalTime(java.util.concurrent.TimeUnit.SECONDS))
                .isEqualTo(30d);
        assertThat(gauge("kex.argos.proposals", "state", "PROPOSED")).isEqualTo(1d);

        clock.now = clock.now.plusSeconds(120);
        assertThat(registry.get("kex.argos.manifest.last.received.age").gauge().value()).isEqualTo(120d);
        proposals.approve(id, "alice", false, null);
        clock.now = clock.now.plusSeconds(10);
        proposals.transition(id, ProposalState.APPLYING, "argos-sync", null);
        proposals.transition(id, ProposalState.FAILED, "argos-sync", "Explorer indisponible");
        clock.now = clock.now.plusSeconds(300);
        proposals.transition(id, ProposalState.APPLYING, "argos-sync", "Reprise");
        clock.now = clock.now.plusSeconds(2);
        proposals.transition(id, ProposalState.APPLIED, "argos-sync", null);
        proposals.transition(id, ProposalState.VERIFIED, "argos-sync", null);

        assertThat(registry.get("kex.argos.proposal.approval.delay").timer()
                .totalTime(java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(120d);
        assertThat(registry.get("kex.argos.reconciliations").tag("outcome", "failed").counter().count()).isEqualTo(1d);
        assertThat(registry.get("kex.argos.reconciliations").tag("outcome", "verified").counter().count()).isEqualTo(1d);
        assertThat(registry.get("kex.argos.reconciliation.duration").tag("outcome", "verified").timer()
                .totalTime(java.util.concurrent.TimeUnit.SECONDS)).as("le dernier essai seulement").isEqualTo(2d);
        assertThat(registry.get("kex.argos.proposal.lead.time").timer().totalTime(java.util.concurrent.TimeUnit.SECONDS))
                .as("de l'approbation à la vérification, reprise comprise").isEqualTo(312d);
        clock.now = clock.now.plusSeconds(2);
        assertThat(gauge("kex.argos.proposals", "state", "VERIFIED")).isEqualTo(1d);
        assertThat(gauge("kex.argos.proposals", "state", "PROPOSED")).isZero();
    }
}
