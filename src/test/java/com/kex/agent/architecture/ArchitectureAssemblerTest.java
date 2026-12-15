// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.architecture.Incompatibility.Kind;
import com.kex.agent.manifest.ManifestOrigin;
import com.kex.agent.manifest.ManifestStatus;
import com.kex.agent.manifest.ReceivedManifest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ArchitectureAssemblerTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");
    private final ArchitectureAssembler assembler = new ArchitectureAssembler(new ObjectMapper());

    static ReceivedManifest manifest(String component, String commit, String kafka, String flowLinks) {
        String document = "{\"schema_version\":\"1.0.0\",\"component\":{\"component_id\":\"" + component
                + "\",\"system\":\"shop\"},\"source\":{\"commit\":\"" + commit + "\"},\"kafka\":" + kafka
                + (flowLinks == null ? "" : ",\"flow_links\":" + flowLinks) + "}";
        return new ReceivedManifest(component, "shop", commit, "sha256:" + component + commit, "1.0.0",
                ManifestStatus.PENDING, ManifestOrigin.API, null, null, T0, T0, document);
    }

    private static final ReceivedManifest ORDERS = manifest("order-service", "c1",
            "{\"produces\":[{\"logical_topic\":\"orders.created\",\"event_type\":\"OrderCreated\"}],"
                    + "\"consumes\":[{\"logical_topic\":\"payments.confirmed\",\"consumer_group\":\"order-service\"}]}",
            "[{\"process_id\":\"o2i\",\"step_name\":\"order-created\",\"step_order\":1}]");
    private static final ReceivedManifest BILLING = manifest("billing-service", "b1",
            "{\"consumes\":[{\"logical_topic\":\"orders.created\",\"consumer_group\":\"billing\","
                    + "\"event_type\":\"OrderCreated\"}]}",
            "[{\"process_id\":\"o2i\",\"step_name\":\"invoiced\",\"step_order\":2}]");

    /** Critère de l'action A2.2. */
    @Test
    void un_consommateur_sans_producteur_est_signale_avec_les_composants_touches() {
        ArchitectureSnapshot snapshot = assembler.assemble(List.of(ORDERS, BILLING), T0);

        assertThat(snapshot.incompatibilities()).filteredOn(i -> i.kind() == Kind.CONSUMER_WITHOUT_PRODUCER)
                .singleElement().satisfies(i -> {
                    assertThat(i.subject()).isEqualTo("payments.confirmed");
                    assertThat(i.components()).containsExactly("order-service");
                    assertThat(i.message()).contains("aucun composant déclaré");
                });
        assertThat(snapshot.warnings()).isEqualTo(1);
    }

    @Test
    void le_graphe_relie_producteurs_et_consommateurs_par_topic_logique() {
        ArchitectureSnapshot snapshot = assembler.assemble(List.of(BILLING, ORDERS), T0);

        assertThat(snapshot.topics()).extracting(ArchitectureSnapshot.TopicNode::logicalTopic)
                .containsExactly("orders.created", "payments.confirmed");
        assertThat(snapshot.topics().get(0).producers()).extracting(ArchitectureSnapshot.Producer::componentId)
                .containsExactly("order-service");
        assertThat(snapshot.topics().get(0).consumers()).extracting(ArchitectureSnapshot.Consumer::componentId)
                .containsExactly("billing-service");
        assertThat(snapshot.manifests()).extracting(ArchitectureSnapshot.ManifestRef::componentId)
                .containsExactly("billing-service", "order-service");
    }

    @Test
    void le_meme_ensemble_redonne_le_meme_identifiant_et_un_autre_commit_en_donne_un_autre() {
        String id = assembler.assemble(List.of(ORDERS, BILLING), T0).id();

        assertThat(assembler.assemble(List.of(BILLING, ORDERS), T0.plusSeconds(60)).id()).isEqualTo(id);
        assertThat(assembler.assemble(List.of(ORDERS, manifest("billing-service", "b2", "{}", null)), T0).id())
                .isNotEqualTo(id);
    }

    @Test
    void type_d_evenement_absent_groupe_partage_et_conflit_d_etape_sont_signales() {
        ReceivedManifest audit = manifest("audit-service", "a1",
                "{\"consumes\":[{\"logical_topic\":\"orders.created\",\"consumer_group\":\"billing\","
                        + "\"event_type\":\"OrderCancelled\"}]}",
                "[{\"process_id\":\"o2i\",\"step_name\":\"audited\",\"step_order\":2}]");

        ArchitectureSnapshot snapshot = assembler.assemble(List.of(ORDERS, BILLING, audit), T0);

        assertThat(snapshot.incompatibilities()).extracting(Incompatibility::kind)
                .contains(Kind.EVENT_TYPE_NOT_PRODUCED, Kind.SHARED_CONSUMER_GROUP, Kind.FLOW_STEP_CONFLICT);
        assertThat(snapshot.incompatibilities()).filteredOn(i -> i.kind() == Kind.EVENT_TYPE_NOT_PRODUCED)
                .singleElement().extracting(Incompatibility::components)
                .isEqualTo(List.of("audit-service", "order-service"));
        assertThat(snapshot.incompatibilities()).filteredOn(i -> i.kind() == Kind.SHARED_CONSUMER_GROUP)
                .singleElement().extracting(Incompatibility::components)
                .isEqualTo(List.of("audit-service", "billing-service"));
        assertThat(snapshot.incompatibilities()).filteredOn(i -> i.kind() == Kind.FLOW_STEP_CONFLICT)
                .singleElement().satisfies(i -> {
                    assertThat(i.subject()).isEqualTo("o2i#2");
                    assertThat(i.components()).containsExactly("audit-service", "billing-service");
                });
    }

    @Test
    void un_topic_produit_sans_consommateur_declare_n_est_qu_une_information() {
        ArchitectureSnapshot snapshot = assembler.assemble(List.of(manifest("order-service", "c1",
                "{\"produces\":[{\"logical_topic\":\"orders.created\",\"event_type\":\"OrderCreated\"}]}", null)), T0);

        assertThat(snapshot.incompatibilities()).singleElement().satisfies(i -> {
            assertThat(i.kind()).isEqualTo(Kind.PRODUCER_WITHOUT_CONSUMER);
            assertThat(i.severity()).isEqualTo(Incompatibility.Severity.INFO);
        });
        assertThat(snapshot.warnings()).isZero();
    }
}
