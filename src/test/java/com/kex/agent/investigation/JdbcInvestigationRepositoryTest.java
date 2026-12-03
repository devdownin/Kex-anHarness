// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.testsupport.FlywayTestSchema;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcInvestigationRepositoryTest {

    static final Instant T = Instant.parse("2026-12-03T08:00:00Z");
    JdbcTemplate jdbc;

    @BeforeEach
    void schema() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:investigations-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        // La vraie migration, pas une DDL réécrite dans le test (docs/PIEGES.md, Persistance).
        FlywayTestSchema.migrate(dataSource);
        jdbc = new JdbcTemplate(dataSource);
    }

    JdbcInvestigationRepository repository() {
        return new JdbcInvestigationRepository(jdbc, new ObjectMapper());
    }

    static Investigation investigation(String id, String tenant, String key, InvestigationState state, long version) {
        return new Investigation(id, tenant, key, state, Map.of("alert_name", "Lag"), InvestigationBudget.DEFAULT, T,
                null, T.plusSeconds(version), 0, 0, List.of(), List.of(), List.of(), null, version);
    }

    @Test
    void un_checkpoint_ne_passe_que_sur_la_version_precedente_du_meme_locataire() {
        var repository = repository();
        repository.save(investigation("INV-1", "t", "t|k", InvestigationState.INGESTED, 0));
        repository.save(investigation("INV-1", "t", "t|k", InvestigationState.TRIAGED, 1));

        assertThat(repository.find("INV-1")).map(Investigation::state).contains(InvestigationState.TRIAGED);
        assertThatThrownBy(() -> repository.save(investigation("INV-1", "t", "t|k", InvestigationState.TRIAGED, 1)))
                .isInstanceOf(InvestigationRepository.CheckpointConflictException.class)
                .hasMessageContaining("attendue 0, trouvée 1");
        assertThatThrownBy(() -> repository.save(investigation("INV-1", "autre", "t|k", InvestigationState.TRIAGED, 2)))
                .isInstanceOf(InvestigationRepository.CheckpointConflictException.class);
        assertThatThrownBy(() -> repository.save(investigation("INV-1", "t", "t|k", InvestigationState.INGESTED, 0)))
                .isInstanceOf(InvestigationRepository.CheckpointConflictException.class);
        assertThat(repository.find("absente")).isEmpty();
    }

    @Test
    void une_seule_investigation_ouverte_par_alerte_meme_entre_deux_repliques() {
        var first = repository();
        var second = repository();
        first.save(investigation("INV-A", "t", "t|k", InvestigationState.INGESTED, 0));

        assertThatThrownBy(() -> second.save(investigation("INV-B", "t", "t|k", InvestigationState.INGESTED, 0)))
                .isInstanceOf(InvestigationRepository.CheckpointConflictException.class)
                .hasMessageContaining("trouvée 0");
        assertThat(second.findOpen("t|k")).map(Investigation::id).contains("INV-A");

        // Une fois terminale, l'alerte peut rouvrir une investigation.
        first.save(investigation("INV-A", "t", "t|k", InvestigationState.CANCELLED, 1));
        assertThat(second.findOpen("t|k")).isEmpty();
        second.save(investigation("INV-B", "t", "t|k", InvestigationState.INGESTED, 0));
        assertThat(first.list("t")).extracting(Investigation::id).containsExactlyInAnyOrder("INV-A", "INV-B");
        assertThat(first.list("autre")).isEmpty();
    }

    @Test
    void la_cle_de_deduplication_longue_est_reduite_a_son_empreinte() {
        String longKey = "t|" + "label=valeur,".repeat(200);
        repository().save(investigation("INV-L", "t", longKey, InvestigationState.INGESTED, 0));

        assertThat(repository().findOpen(longKey)).map(Investigation::dedupKey).contains(longKey);
        assertThat(JdbcInvestigationRepository.hash(longKey)).hasSize(64);
    }

    @Test
    void le_moteur_rejoint_linvestigation_ouverte_par_une_autre_replique_au_meme_instant() {
        var shared = repository();
        shared.save(investigation("INV-AUTRE", "t", InvestigationEngine.dedupKey("t", "s", "Lag", Map.of()),
                InvestigationState.INGESTED, 0));
        // La lecture de cette réplique est antérieure à l'écriture de l'autre : elle ne voit rien.
        InvestigationRepository stale = new InvestigationRepository() {
            private boolean first = true;
            @Override public Optional<Investigation> find(String id) { return shared.find(id); }
            @Override public Optional<Investigation> findOpen(String key) {
                if (first) { first = false; return Optional.empty(); }
                return shared.findOpen(key);
            }
            @Override public List<Investigation> list(String tenant) { return shared.list(tenant); }
            @Override public void save(Investigation investigation) { shared.save(investigation); }
        };
        var engine = new InvestigationEngine(stale, new HypothesisEngine(0.85), tenant -> InvestigationBudget.DEFAULT,
                Set.of(), java.time.Clock.systemUTC());

        var ingestion = engine.ingest("t", "s", "Lag", Map.of(), Map.of());

        assertThat(ingestion.duplicate()).isTrue();
        assertThat(ingestion.investigation().id()).isEqualTo("INV-AUTRE");
    }

    @Test
    void un_document_illisible_est_signale() {
        jdbc.update("INSERT INTO kex_investigations (id, tenant, dedup_key, state, version, document, created_at, updated_at)"
                + " VALUES ('INV-X', 't', 'k', 'INGESTED', 0, '{tronqué', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");

        assertThatThrownBy(() -> repository().find("INV-X")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("illisible");
    }
}
