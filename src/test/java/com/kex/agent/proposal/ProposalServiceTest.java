// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * De la réception du manifeste à la validation, avec le vrai enchaînement d'événements et un dépôt
 * de fichiers : redémarrer, c'est reconstruire le service sur le même dossier.
 */
class ProposalServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC);
    private static final ProposalProperties PROPERTIES = new ProposalProperties(
            Map.of("team-orders", List.of("alice")), "/inutilise");

    @TempDir
    Path directory;

    private ProposalService proposals;
    private ArchitectureReconciliation architecture;
    private ManifestService manifests;

    private ProposalService start() {
        proposals = new ProposalService(new FileProposalRepository(MAPPER, directory), PROPERTIES, MAPPER, CLOCK);
        manifests = new ManifestService(new InMemoryManifestStore(), MAPPER, CLOCK,
                event -> architecture.onManifestReceived((ManifestReceivedEvent) event));
        architecture = new ArchitectureReconciliation(manifests, InMemoryArchitectureSnapshotStoreAccess.create(), MAPPER,
                CLOCK, event -> proposals.propose((ArchitectureSnapshotTaken) event));
        return proposals;
    }

    private SupervisionProposal receive(String commit, Instant publishedAt) throws Exception {
        manifests.receive(ManifestServiceTestSupport.manifest(commit), ManifestOrigin.API, null, null, publishedAt);
        return proposals.find(ProposalService.idOf("order-service", commit)).orElseThrow();
    }

    @Test
    void un_manifeste_en_vigueur_devient_une_proposition_qui_recopie_ses_declarations() throws Exception {
        start();

        SupervisionProposal proposal = receive("c1", null);

        assertThat(proposal.state()).isEqualTo(ProposalState.PROPOSED);
        assertThat(proposal.owner()).isEqualTo("team-orders");
        assertThat(proposal.content().processes()).singleElement().satisfies(p -> {
            assertThat(p.processId()).isEqualTo("order-to-invoice");
            assertThat(p.topics()).containsExactly("orders.created");
            assertThat(p.businessKey()).isEqualTo("$.orderId");
        });
        assertThat(proposal.content().metrics()).extracting(ProposalContent.MetricProposal::nfrId)
                .containsExactly("NFR-LAT-01", "NFR-O2I-01");
        assertThat(proposal.content().unsupervised()).containsExactly("NFR-CPU-01");
        assertThat(proposal.content().incompatibilities()).extracting(i -> i.subject())
                .contains("payments.confirmed");
        assertThat(proposal.history()).singleElement().extracting(SupervisionProposal.Transition::actor)
                .isEqualTo(ProposalService.SYSTEM_ACTOR);
    }

    @Test
    void seuls_un_admin_ou_un_representant_du_proprietaire_tranchent() throws Exception {
        start();
        String id = receive("c1", null).id();

        assertThatThrownBy(() -> proposals.approve(id, "mallory", false, null))
                .isInstanceOf(ProposalForbiddenException.class).hasMessageContaining("team-orders");
        assertThat(proposals.approve(id, "alice", false, null)).satisfies(p -> {
            assertThat(p.state()).isEqualTo(ProposalState.APPROVED);
            assertThat(p.approvedBy()).isEqualTo("alice");
        });
    }

    /** Critère de l'action A2.3 : approbateur distinct de l'exécutant. */
    @Test
    void l_approbateur_ne_peut_pas_executer() throws Exception {
        start();
        String id = receive("c1", null).id();
        proposals.approve(id, "admin", true, "ok");

        assertThatThrownBy(() -> proposals.transition(id, ProposalState.APPLYING, "admin", "j'applique"))
                .isInstanceOf(ProposalForbiddenException.class);
        assertThat(proposals.transition(id, ProposalState.APPLYING, "reconciliateur", "appliquer").state())
                .isEqualTo(ProposalState.APPLYING);
    }

    /** Critère de l'action A2.3 : transitions persistées, reprise après redémarrage. */
    @Test
    void les_transitions_survivent_a_un_redemarrage_et_la_reprise_repart_d_applying() throws Exception {
        start();
        String id = receive("c1", null).id();
        proposals.approve(id, "alice", false, null);
        proposals.transition(id, ProposalState.APPLYING, "reconciliateur", "appliquer");
        proposals.transition(id, ProposalState.FAILED, "reconciliateur", "Explorer injoignable");

        ProposalService restarted = start();

        SupervisionProposal reread = restarted.find(id).orElseThrow();
        assertThat(reread.state()).isEqualTo(ProposalState.FAILED);
        assertThat(reread.approvedBy()).isEqualTo("alice");
        assertThat(reread.history()).extracting(SupervisionProposal.Transition::to).containsExactly(
                ProposalState.PROPOSED, ProposalState.APPROVED, ProposalState.APPLYING, ProposalState.FAILED);
        assertThat(restarted.transition(id, ProposalState.APPLYING, "reconciliateur", "reprise").revision())
                .isEqualTo(4);
    }

    @Test
    void une_transition_hors_table_et_un_refus_sans_motif_sont_refuses() throws Exception {
        start();
        String id = receive("c1", null).id();

        assertThatThrownBy(() -> proposals.transition(id, ProposalState.APPLIED, "x", null))
                .isInstanceOf(ProposalConflictException.class);
        assertThatThrownBy(() -> proposals.transition(id, ProposalState.APPROVED, "x", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> proposals.reject(id, "alice", false, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(proposals.reject(id, "alice", false, "seuil irréaliste").state()).isEqualTo(ProposalState.REJECTED);
        assertThatThrownBy(() -> proposals.approve(id, "alice", false, null)).isInstanceOf(ProposalConflictException.class);
        assertThatThrownBy(() -> proposals.approve("inconnue", "alice", true, null))
                .isInstanceOf(ProposalNotFoundException.class);
    }

    /** Critère de l'étape 2 : un manifeste plus récent rend l'ancien SUPERSEDED — rien en cours n'est interrompu. */
    @Test
    void un_manifeste_plus_recent_remplace_ce_qui_n_a_rien_applique() throws Exception {
        start();
        String proposed = receive("c1", Instant.parse("2026-12-10T08:00:00Z")).id();
        String applying = receive("c2", Instant.parse("2026-12-10T08:30:00Z")).id();
        assertThat(proposals.find(proposed).orElseThrow().state()).isEqualTo(ProposalState.SUPERSEDED);
        proposals.approve(applying, "alice", false, null);
        proposals.transition(applying, ProposalState.APPLYING, "reconciliateur", "appliquer");

        String latest = receive("c3", Instant.parse("2026-12-10T09:00:00Z")).id();

        assertThat(proposals.find(applying).orElseThrow().state()).isEqualTo(ProposalState.APPLYING);
        assertThat(proposals.list(ProposalState.PROPOSED)).extracting(SupervisionProposal::id).containsExactly(latest);
    }

    @Test
    void un_ancien_commit_rattrape_apres_un_recent_ne_propose_rien() throws Exception {
        start();
        receive("c2", Instant.parse("2026-12-10T09:00:00Z"));

        manifests.receive(ManifestServiceTestSupport.manifest("c1"), ManifestOrigin.CATCH_UP, null, null,
                Instant.parse("2026-12-10T08:00:00Z"));

        assertThat(proposals.find(ProposalService.idOf("order-service", "c1"))).isEmpty();
    }
}
