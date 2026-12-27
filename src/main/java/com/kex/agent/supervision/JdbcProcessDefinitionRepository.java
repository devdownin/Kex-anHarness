// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** La clé primaire arbitre aussi deux créations concurrentes depuis deux répliques distinctes. */
class JdbcProcessDefinitionRepository implements ProcessDefinitionRepository {

    /** Un mapper à soi : l'observation est un record simple, sa forme ne dépend pas de la configuration web. */
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;

    JdbcProcessDefinitionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<MonitoredProcess> all() {
        return jdbc.query("SELECT id, name, description, hint, observation FROM kex_supervision_process ORDER BY id",
                (rs, index) -> new MonitoredProcess(rs.getString("id"), rs.getString("name"),
                        rs.getString("description"), rs.getString("hint"), null, null, null,
                        read(rs.getString("observation"))));
    }

    @Override
    public void create(MonitoredProcess process) {
        try {
            jdbc.update("INSERT INTO kex_supervision_process (id, name, description, hint, observation) "
                    + "VALUES (?, ?, ?, ?, ?)",
                    process.id(), process.name(), process.description(), process.hint(), write(process.observation()));
        }
        catch (DuplicateKeyException ex) {
            throw new ProcessDefinitionConflict(process.id());
        }
    }

    @Override
    public void upsert(MonitoredProcess process) {
        int updated = jdbc.update("UPDATE kex_supervision_process SET name = ?, description = ?, hint = ?, "
                + "observation = ? WHERE id = ?",
                process.name(), process.description(), process.hint(), write(process.observation()), process.id());
        if (updated == 0) {
            create(process);
        }
    }

    private static ProcessObservation read(String value) {
        if (value == null) {
            return null;
        }
        try {
            return JSON.readValue(value, ProcessObservation.class);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Observation de processus illisible en base", ex);
        }
    }

    private static String write(ProcessObservation observation) {
        if (observation == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(observation);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Observation de processus impossible à sérialiser", ex);
        }
    }
}
