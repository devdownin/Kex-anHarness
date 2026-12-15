// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.testsupport.FlywayTestSchema;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Les deux dépôts tiennent le même contrat : création unique et remplacement à révision attendue. */
class ProposalRepositoryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    @TempDir
    Path directory;

    private ProposalRepository repository(String kind) {
        if (kind.equals("file")) {
            return new FileProposalRepository(MAPPER, directory);
        }
        SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
        dataSource.setDriverClass(org.h2.Driver.class);
        dataSource.setUrl("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        FlywayTestSchema.migrate(dataSource);
        return new JdbcProposalRepository(new JdbcTemplate(dataSource), MAPPER);
    }

    private static SupervisionProposal proposal() {
        return new SupervisionProposal(ProposalService.idOf("order-service", "c1"), "order-service", "c1", "sha256:x",
                "team-orders", "sha256:s", new ProposalContent(List.of(), List.of(), List.of(), List.of()),
                ProposalState.PROPOSED, 0, Instant.parse("2026-12-10T10:00:00Z"), null, List.of());
    }

    @ParameterizedTest
    @ValueSource(strings = {"file", "jdbc"})
    void une_proposition_n_est_creee_qu_une_fois(String kind) {
        ProposalRepository repository = repository(kind);

        assertThat(repository.create(proposal())).isTrue();
        assertThat(repository.create(proposal())).isFalse();
        assertThat(repository.list()).singleElement().isEqualTo(proposal());
    }

    /** Deux validations concurrentes : une seule passe. */
    @ParameterizedTest
    @ValueSource(strings = {"file", "jdbc"})
    void un_remplacement_sur_une_revision_perimee_echoue(String kind) {
        ProposalRepository repository = repository(kind);
        repository.create(proposal());
        SupervisionProposal approved = proposal().moved(ProposalState.APPROVED, "alice", Instant.EPOCH, null);
        SupervisionProposal rejected = proposal().moved(ProposalState.REJECTED, "bob", Instant.EPOCH, "non");

        assertThat(repository.replace(approved, 0)).isTrue();
        assertThat(repository.replace(rejected, 0)).isFalse();
        assertThat(repository.find(approved.id())).contains(approved);
        assertThat(repository.find("pas-un-identifiant")).isEmpty();
    }
}
