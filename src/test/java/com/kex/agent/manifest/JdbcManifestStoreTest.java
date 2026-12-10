// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.testsupport.FlywayTestSchema;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Deux magasins sur la même base : deux répliques qui reçoivent le même événement. */
class JdbcManifestStoreTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    private final JdbcTemplate jdbcTemplate = jdbc();
    private final ManifestService premiere = service();
    private final ManifestService seconde = service();

    private ManifestService service() {
        return new ManifestService(new JdbcManifestStore(jdbcTemplate), MAPPER, Clock.fixed(T0, ZoneOffset.UTC));
    }

    private static JdbcTemplate jdbc() {
        SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
        dataSource.setDriverClass(org.h2.Driver.class);
        dataSource.setUrl("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        FlywayTestSchema.migrate(dataSource);
        return new JdbcTemplate(dataSource);
    }

    @Test
    void deux_repliques_ne_gardent_qu_un_exemplaire_du_meme_manifeste() throws IOException {
        assertThat(premiere.receive(ManifestServiceTest.manifest("c1"), ManifestOrigin.EVENT, null, null, null)
                .imported()).isTrue();

        assertThat(seconde.receive(ManifestServiceTest.manifest("c1"), ManifestOrigin.EVENT, null, null, null)
                .imported()).isFalse();
        assertThat(seconde.history("order-service")).hasSize(1);
    }

    @Test
    void le_remplacement_est_partage_et_le_document_relu_intact() throws IOException {
        String c2 = ManifestServiceTest.manifest("c2", "OrderPlaced");
        premiere.receive(ManifestServiceTest.manifest("c1"), ManifestOrigin.EVENT, null, null, T0.minusSeconds(60));
        seconde.receive(c2, ManifestOrigin.CATCH_UP, "/manifests/order-service/c2.json", "/s", T0);

        assertThat(premiere.current()).singleElement().satisfies(m -> {
            assertThat(m.commit()).isEqualTo("c2");
            assertThat(m.document()).isEqualTo(c2);
            assertThat(m.origin()).isEqualTo(ManifestOrigin.CATCH_UP);
            assertThat(m.signature()).isEqualTo("/s");
        });
        assertThat(premiere.history("order-service")).extracting(ReceivedManifest::status)
                .containsExactly(ManifestStatus.PENDING, ManifestStatus.SUPERSEDED);
    }

    /** Le verrou à son nom ne prend pas celui du cycle de supervision. */
    @Test
    void le_verrou_du_rattrapage_est_distinct_de_celui_du_cycle() {
        var rattrapage = new com.kex.agent.supervision.JdbcCycleLock(ManifestConfig.LOCK_NAME, jdbcTemplate,
                Clock.fixed(T0, ZoneOffset.UTC), java.time.Duration.ofMinutes(10));
        var autre = new com.kex.agent.supervision.JdbcCycleLock("supervision-cycle", jdbcTemplate,
                Clock.fixed(T0, ZoneOffset.UTC), java.time.Duration.ofMinutes(10));

        assertThat(rattrapage.acquire()).isTrue();
        assertThat(autre.acquire()).isTrue();
        assertThat(rattrapage.acquire()).isFalse();
    }
}
