// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.workspace.MissionModels.MissionRecord;
import com.kex.agent.workspace.MissionModels.MissionStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import static org.assertj.core.api.Assertions.assertThat;

class MissionStoreTest {

    @TempDir
    java.nio.file.Path directory;

    @Test
    void stockage_fichier_et_sql_isolent_les_locataires_et_persistent_les_mises_a_jour() throws Exception {
        var database = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        try {
            try (var connection = database.getConnection()) {
                ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/V14__workspace_missions.sql"));
            }
            var json = new ObjectMapper().findAndRegisterModules();
            for (var store : List.of(new MissionStore(json, directory), new MissionStore(json, new JdbcTemplate(database)))) {
                assertThat(store.list("equipe-a")).isEmpty();
                String id = UUID.randomUUID().toString();
                Instant now = Instant.now();
                var created = new MissionRecord(id, "equipe-a", "alice", "understand-topic", "Comprendre un topic",
                        "orders.events", null, null, MissionStage.FRAMED, MissionEvaluator.initialEvaluation(),
                        false, false, null, now, now, null);
                store.save(created);

                assertThat(store.find("equipe-b", id)).isEmpty();
                assertThat(store.list("equipe-a")).hasSize(1);
                assertThat(store.find("equipe-a", "../secret")).isEmpty();

                var updated = new MissionRecord(id, "equipe-a", "alice", "understand-topic", "Comprendre un topic",
                        "orders.events", UUID.randomUUID().toString(), "owner-hash", MissionStage.VERIFIED,
                        MissionEvaluator.initialEvaluation(), false, true, "ok", now, now.plusSeconds(10),
                        now.plusSeconds(10));
                store.save(updated);

                assertThat(store.find("equipe-a", id).orElseThrow().stage()).isEqualTo(MissionStage.VERIFIED);
            }
        }
        finally {
            database.shutdown();
        }
    }
}
