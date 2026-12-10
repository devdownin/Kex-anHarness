// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.kex.agent.manifest.InMemoryManifestStore;
import com.kex.agent.manifest.ManifestHash;
import com.kex.agent.manifest.ManifestOrigin;
import com.kex.agent.manifest.ManifestReceivedEvent;
import com.kex.agent.manifest.ManifestService;
import com.kex.agent.testsupport.FlywayTestSchema;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/** De la réception à l'instantané, par l'événement que publie Manifest Management. */
class ArchitectureReconciliationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    private final AtomicReference<ArchitectureReconciliation> reconciliation = new AtomicReference<>();
    private final ManifestService manifests = new ManifestService(new InMemoryManifestStore(), MAPPER,
            Clock.fixed(T0, ZoneOffset.UTC),
            event -> reconciliation.get().onManifestReceived((ManifestReceivedEvent) event));

    private static String document(String component, String commit, String kafka) throws Exception {
        ObjectNode node = (ObjectNode) MAPPER.readTree("{\"schema_version\":\"1.0.0\",\"component\":{\"component_id\":\""
                + component + "\",\"system\":\"shop\"},\"source\":{\"commit\":\"" + commit + "\"},\"kafka\":" + kafka + "}");
        node.put("content_hash", ManifestHash.contentHash(node));
        return MAPPER.writeValueAsString(node);
    }

    @Test
    void chaque_manifeste_neuf_produit_un_instantane_qui_nomme_les_versions_lues() throws Exception {
        InMemoryArchitectureSnapshotStore store = new InMemoryArchitectureSnapshotStore(10);
        reconciliation.set(new ArchitectureReconciliation(manifests, store, MAPPER, new TickingClock()));
        assertThat(reconciliation.get().latest()).isEmpty();
        assertThat(reconciliation.get().snapshot()).isEmpty();

        manifests.receive(document("billing-service", "b1",
                "{\"consumes\":[{\"logical_topic\":\"orders.created\",\"consumer_group\":\"billing\"}]}"),
                ManifestOrigin.API, null, null, T0);
        ArchitectureSnapshot first = reconciliation.get().latest().orElseThrow();
        assertThat(first.incompatibilities()).extracting(Incompatibility::kind)
                .containsExactly(Incompatibility.Kind.CONSUMER_WITHOUT_PRODUCER);

        manifests.receive(document("order-service", "c1",
                "{\"produces\":[{\"logical_topic\":\"orders.created\",\"event_type\":\"OrderCreated\"}]}"),
                ManifestOrigin.API, null, null, T0);
        ArchitectureSnapshot second = reconciliation.get().latest().orElseThrow();

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.incompatibilities()).isEmpty();
        assertThat(second.manifests()).extracting(ArchitectureSnapshot.ManifestRef::commit).containsExactly("b1", "c1");
        assertThat(reconciliation.get().find(first.id())).isPresent();
        assertThat(reconciliation.get().recent(10)).hasSize(2);
    }

    @Test
    void le_magasin_jdbc_relit_l_instantane_entier_sans_doublon() throws Exception {
        SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
        dataSource.setDriverClass(org.h2.Driver.class);
        dataSource.setUrl("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        FlywayTestSchema.migrate(dataSource);
        JdbcArchitectureSnapshotStore store = new JdbcArchitectureSnapshotStore(new JdbcTemplate(dataSource), MAPPER);
        reconciliation.set(new ArchitectureReconciliation(manifests, store, MAPPER, Clock.fixed(T0, ZoneOffset.UTC)));
        manifests.receive(document("billing-service", "b1",
                "{\"consumes\":[{\"logical_topic\":\"orders.created\",\"consumer_group\":\"billing\"}]}"),
                ManifestOrigin.API, null, null, T0);

        ArchitectureSnapshot again = reconciliation.get().snapshot().orElseThrow();

        assertThat(store.recent(10)).singleElement().isEqualTo(again);
        assertThat(store.find(again.id())).contains(again);
    }

    @Test
    void le_magasin_en_memoire_est_borne() {
        InMemoryArchitectureSnapshotStore store = new InMemoryArchitectureSnapshotStore(2);
        for (int i = 0; i < 3; i++) {
            store.save(new ArchitectureSnapshot("s" + i, T0.plusSeconds(i), java.util.List.of(), java.util.List.of(),
                    java.util.List.of()));
        }

        assertThat(store.recent(10)).extracting(ArchitectureSnapshot::id).containsExactly("s2", "s1");
    }

    /** Chaque lecture avance d'une seconde : deux instantanés successifs ne sont pas datés pareil. */
    private static final class TickingClock extends Clock {

        private Instant now = T0;

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public synchronized Instant instant() {
            now = now.plusSeconds(1);
            return now;
        }
    }
}
