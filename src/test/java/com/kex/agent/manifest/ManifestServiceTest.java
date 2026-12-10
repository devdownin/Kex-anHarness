// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ManifestServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    private final InMemoryManifestStore store = new InMemoryManifestStore();
    private final ManifestService service = new ManifestService(store, MAPPER, Clock.fixed(T0, ZoneOffset.UTC));

    /** L'exemple d'Argos au commit donné, empreinte recalculée : le commit n'entre pas dans la projection. */
    static String manifest(String commit) throws IOException {
        ObjectNode node = ManifestHashTest.fixture("supervision-manifest.json");
        ((ObjectNode) node.get("source")).put("commit", commit);
        return MAPPER.writeValueAsString(node);
    }

    static String manifest(String commit, String eventType) throws IOException {
        ObjectNode node = ManifestHashTest.fixture("supervision-manifest.json");
        ((ObjectNode) node.get("source")).put("commit", commit);
        ((ObjectNode) node.at("/kafka/produces/0")).put("event_type", eventType);
        node.put("content_hash", ManifestHash.contentHash(node));
        return MAPPER.writeValueAsString(node);
    }

    @Test
    void un_manifeste_valide_est_recu_en_attente() throws IOException {
        ManifestService.Receipt receipt = service.receive(manifest("c1"), ManifestOrigin.API, null, null, null);

        assertThat(receipt.imported()).isTrue();
        assertThat(receipt.manifest()).satisfies(m -> {
            assertThat(m.componentId()).isEqualTo("order-service");
            assertThat(m.status()).isEqualTo(ManifestStatus.PENDING);
            assertThat(m.publishedAt()).isEqualTo(T0);
        });
    }

    @Test
    void le_meme_manifeste_recu_deux_fois_n_est_garde_qu_une() throws IOException {
        service.receive(manifest("c1"), ManifestOrigin.EVENT, null, null, null);

        ManifestService.Receipt again = service.receive(manifest("c1"), ManifestOrigin.CATCH_UP, null, null, null);

        assertThat(again.imported()).isFalse();
        assertThat(again.manifest().origin()).isEqualTo(ManifestOrigin.EVENT);
        assertThat(store.history("order-service")).hasSize(1);
    }

    @Test
    void un_second_contrat_pour_le_meme_commit_est_refuse() throws IOException {
        service.receive(manifest("c1"), ManifestOrigin.API, null, null, null);

        assertThatThrownBy(() -> service.receive(manifest("c1", "OrderPlaced"), ManifestOrigin.API, null, null, null))
                .isInstanceOf(ManifestConflictException.class).hasMessageContaining("Un commit n'a qu'un contrat");
    }

    @Test
    void une_empreinte_qui_ne_decrit_pas_le_document_est_refusee() throws IOException {
        ObjectNode node = (ObjectNode) MAPPER.readTree(manifest("c1"));
        ((ObjectNode) node.at("/kafka/produces/0")).put("event_type", "Modifié");

        assertThatThrownBy(() -> service.receive(MAPPER.writeValueAsString(node), ManifestOrigin.API, null, null, null))
                .isInstanceOf(ManifestRejectedException.class).hasMessageContaining("ne décrit pas ce document");
    }

    @Test
    void une_version_majeure_inconnue_et_une_identite_absente_sont_refusees_avec_leurs_raisons() throws IOException {
        ObjectNode node = (ObjectNode) MAPPER.readTree(manifest("c1"));
        node.put("schema_version", "2.0.0");
        ((ObjectNode) node.get("component")).remove("component_id");

        assertThatThrownBy(() -> service.receive(MAPPER.writeValueAsString(node), ManifestOrigin.API, null, null, null))
                .isInstanceOfSatisfying(ManifestRejectedException.class, e -> assertThat(e.reasons())
                        .anyMatch(r -> r.contains("version majeure 1"))
                        .anyMatch(r -> r.contains("component_id")));
    }

    @Test
    void un_document_qui_n_est_pas_un_objet_json_est_refuse() {
        assertThatThrownBy(() -> service.receive("[1]", ManifestOrigin.API, null, null, null))
                .isInstanceOf(ManifestRejectedException.class);
        assertThatThrownBy(() -> service.receive("{pas du json", ManifestOrigin.API, null, null, null))
                .isInstanceOf(ManifestRejectedException.class).hasMessageContaining("JSON illisible");
    }

    @Test
    void un_chemin_qui_ne_correspond_pas_au_manifeste_est_refuse() {
        assertThatThrownBy(() -> service.receive(manifest("c1"), ManifestOrigin.CATCH_UP,
                "/manifests/order-service/c2.json", null, null))
                .isInstanceOf(ManifestRejectedException.class).hasMessageContaining("n'est pas celui de ce manifeste");
    }

    /** Critère de l'étape 2 : un manifeste plus récent rend l'ancien SUPERSEDED. */
    @Test
    void un_manifeste_plus_recent_remplace_l_ancien() throws IOException {
        service.receive(manifest("c1"), ManifestOrigin.EVENT, null, null, T0.minusSeconds(60));
        service.receive(manifest("c2", "OrderPlaced"), ManifestOrigin.EVENT, null, null, T0);

        assertThat(store.find("order-service", "c1")).get().extracting(ReceivedManifest::status)
                .isEqualTo(ManifestStatus.SUPERSEDED);
        assertThat(service.current()).extracting(ReceivedManifest::commit).containsExactly("c2");
    }

    /** Le rattrapage peut livrer un ancien commit après un plus récent : il ne doit pas le remplacer. */
    @Test
    void un_manifeste_ancien_recu_apres_un_recent_arrive_deja_remplace() throws IOException {
        service.receive(manifest("c2", "OrderPlaced"), ManifestOrigin.EVENT, null, null, T0);
        ManifestService.Receipt late = service.receive(manifest("c1"), ManifestOrigin.CATCH_UP, null, null,
                T0.minusSeconds(60));

        assertThat(late.manifest().status()).isEqualTo(ManifestStatus.SUPERSEDED);
        assertThat(service.history("order-service")).extracting(ReceivedManifest::commit).containsExactly("c2", "c1");
    }
}
