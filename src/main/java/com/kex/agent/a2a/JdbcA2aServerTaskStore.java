// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Tâches du serveur A2A en base, sous le profil {@code shared-memory} : une tâche lancée par une
 * réplique se lit et s'annule depuis une autre. Les transitions sont des {@code UPDATE} gardés par
 * l'état, si bien qu'une annulation et une fin concurrentes ne peuvent pas s'écraser.
 */
public final class JdbcA2aServerTaskStore implements A2aServerTaskStore {

    private static final String ACTIVE = "state NOT IN ('TASK_STATE_COMPLETED', 'TASK_STATE_FAILED', "
            + "'TASK_STATE_CANCELED', 'TASK_STATE_REJECTED')";
    private static final TypeReference<List<A2aTask.Artifact>> ARTIFACTS = new TypeReference<>() { };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final int maxTasksPerTenant;

    public JdbcA2aServerTaskStore(JdbcTemplate jdbc, ObjectMapper json, Clock clock, int maxTasksPerTenant) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.maxTasksPerTenant = Math.max(1, maxTasksPerTenant);
    }

    @Override
    public void create(String tenant, A2aTask task) {
        // Même règle qu'en mémoire : les tâches terminées les plus anciennes partent d'abord, une
        // tâche active jamais. Approximatif entre répliques concurrentes, exact pour une seule.
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM kex_a2a_server_tasks WHERE tenant = ?",
                Integer.class, tenant);
        int excess = (count == null ? 0 : count) - maxTasksPerTenant + 1;
        if (excess > 0) {
            List<String> oldest = jdbc.queryForList("SELECT id FROM kex_a2a_server_tasks WHERE tenant = ? AND NOT ("
                    + ACTIVE + ") ORDER BY updated_at ASC", String.class, tenant);
            for (String id : oldest.subList(0, Math.min(excess, oldest.size()))) {
                jdbc.update("DELETE FROM kex_a2a_server_tasks WHERE tenant = ? AND id = ?", tenant, id);
            }
            if (oldest.size() < excess) {
                throw new A2aServerBusyException("Trop de tâches A2A actives pour ce locataire (" + maxTasksPerTenant + ")");
            }
        }
        Timestamp now = Timestamp.from(clock.instant());
        jdbc.update("""
                INSERT INTO kex_a2a_server_tasks (tenant, id, context_id, state, status_message, artifacts_json,
                    observed_at, remote_agent_id, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, tenant, task.id(), task.contextId(), task.state().name(), task.statusMessage(),
                serialize(task.artifacts()), task.observedAt(), task.remoteAgentId(), now, now);
    }

    @Override
    public A2aTask complete(String tenant, A2aTask task) {
        int updated = jdbc.update("UPDATE kex_a2a_server_tasks SET context_id = ?, state = ?, status_message = ?, "
                        + "artifacts_json = ?, observed_at = ?, updated_at = ? WHERE tenant = ? AND id = ? AND " + ACTIVE,
                task.contextId(), task.state().name(), task.statusMessage(), serialize(task.artifacts()),
                task.observedAt(), Timestamp.from(clock.instant()), tenant, task.id());
        if (updated == 1) return task;
        return find(tenant, task.id()).orElse(task);
    }

    @Override
    public Optional<A2aTask> find(String tenant, String taskId) {
        if (tenant == null || taskId == null || taskId.isBlank()) return Optional.empty();
        return jdbc.query("""
                SELECT id, context_id, state, status_message, artifacts_json, observed_at, remote_agent_id
                FROM kex_a2a_server_tasks WHERE tenant = ? AND id = ?
                """, this::mapRow, tenant, taskId).stream().findFirst();
    }

    @Override
    public Optional<A2aTask> cancel(String tenant, String taskId, String canceledAt, String reason) {
        Optional<A2aTask> current = find(tenant, taskId);
        if (current.isEmpty() || current.get().state().isTerminal()) return current;
        A2aTask canceled = A2aServerTaskStore.canceled(current.get(), canceledAt, reason);
        return Optional.of(complete(tenant, canceled));
    }

    private A2aTask mapRow(ResultSet rs, int rowNum) throws SQLException {
        List<A2aTask.Artifact> artifacts;
        try {
            String raw = rs.getString("artifacts_json");
            artifacts = raw == null || raw.isBlank() ? List.of() : json.readValue(raw, ARTIFACTS);
        }
        catch (JsonProcessingException ex) {
            throw new SQLException("Artefacts A2A illisibles", ex);
        }
        return new A2aTask(rs.getString("id"), rs.getString("context_id"),
                A2aTaskState.fromProtocol(rs.getString("state")), rs.getString("status_message"), artifacts,
                rs.getString("observed_at"), rs.getString("remote_agent_id"));
    }

    private String serialize(List<A2aTask.Artifact> artifacts) {
        try {
            return json.writeValueAsString(artifacts);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Artefacts A2A non sérialisables", ex);
        }
    }
}
