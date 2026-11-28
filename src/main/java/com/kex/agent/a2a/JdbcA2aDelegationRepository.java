// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

/** Dépôt JDBC des délégations A2A, actif uniquement sous le profil {@code shared-memory}. */
public final class JdbcA2aDelegationRepository implements A2aDelegationRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcA2aDelegationRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public List<A2aDelegationRecord> list(String owner) {
        return jdbc.query("""
                SELECT id, owner, actor, idempotency_key, agent_id, remote_task_id, context_id,
                       workspace_request_id, durable_task_id, state, input_message, status_message,
                       artifacts_json, evidence_hash, delegation_context_json, expires_at,
                       revision, created_at, updated_at
                FROM kex_a2a_delegations
                WHERE owner = ?
                ORDER BY updated_at DESC
                """, this::mapRow, owner);
    }

    @Override
    public Optional<A2aDelegationRecord> findById(String owner, String id) {
        return jdbc.query("""
                SELECT id, owner, actor, idempotency_key, agent_id, remote_task_id, context_id,
                       workspace_request_id, durable_task_id, state, input_message, status_message,
                       artifacts_json, evidence_hash, delegation_context_json, expires_at,
                       revision, created_at, updated_at
                FROM kex_a2a_delegations
                WHERE owner = ? AND id = ?
                """, this::mapRow, owner, id).stream().findFirst();
    }

    @Override
    public Optional<A2aDelegationRecord> findByIdempotencyKey(String owner, String idempotencyKey) {
        return jdbc.query("""
                SELECT id, owner, actor, idempotency_key, agent_id, remote_task_id, context_id,
                       workspace_request_id, durable_task_id, state, input_message, status_message,
                       artifacts_json, evidence_hash, delegation_context_json, expires_at,
                       revision, created_at, updated_at
                FROM kex_a2a_delegations
                WHERE owner = ? AND idempotency_key = ?
                """, this::mapRow, owner, idempotencyKey).stream().findFirst();
    }

    @Override
    public void create(A2aDelegationRecord record) {
        jdbc.update("""
                INSERT INTO kex_a2a_delegations (
                    id, owner, actor, idempotency_key, agent_id, remote_task_id, context_id,
                    workspace_request_id, durable_task_id, state, input_message, status_message,
                    artifacts_json, evidence_hash, delegation_context_json, expires_at,
                    revision, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                record.id(), record.owner(), record.actor(), record.idempotencyKey(), record.agentId(),
                record.remoteTaskId(), record.contextId(), record.workspaceRequestId(), record.durableTaskId(),
                record.state().name(), record.inputMessage(), record.statusMessage(),
                serialize(record.artifacts()), record.evidenceHash(), serialize(record.delegationContext()),
                record.expiresAt() == null ? null : Timestamp.from(record.expiresAt()),
                record.revision(), Timestamp.from(record.createdAt()), Timestamp.from(record.updatedAt()));
    }

    @Override
    public boolean replace(A2aDelegationRecord record, long expectedRevision) {
        int updated = jdbc.update("""
                UPDATE kex_a2a_delegations
                SET remote_task_id = ?, context_id = ?, state = ?, status_message = ?,
                    artifacts_json = ?, evidence_hash = ?, delegation_context_json = ?,
                    expires_at = ?, revision = ?, updated_at = ?
                WHERE owner = ? AND id = ? AND revision = ?
                """,
                record.remoteTaskId(), record.contextId(), record.state().name(), record.statusMessage(),
                serialize(record.artifacts()), record.evidenceHash(), serialize(record.delegationContext()),
                record.expiresAt() == null ? null : Timestamp.from(record.expiresAt()),
                record.revision(), Timestamp.from(record.updatedAt()),
                record.owner(), record.id(), expectedRevision);
        return updated == 1;
    }

    private A2aDelegationRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
        Timestamp expires = rs.getTimestamp("expires_at");
        Timestamp created = rs.getTimestamp("created_at");
        Timestamp updated = rs.getTimestamp("updated_at");
        return new A2aDelegationRecord(
                rs.getString("id"),
                rs.getString("owner"),
                rs.getString("actor"),
                rs.getString("idempotency_key"),
                rs.getString("agent_id"),
                rs.getString("remote_task_id"),
                rs.getString("context_id"),
                rs.getString("workspace_request_id"),
                rs.getString("durable_task_id"),
                A2aTaskState.fromProtocol(rs.getString("state")),
                rs.getString("input_message"),
                rs.getString("status_message"),
                deserializeArtifacts(rs.getString("artifacts_json")),
                rs.getString("evidence_hash"),
                deserializeContext(rs.getString("delegation_context_json")),
                expires == null ? null : expires.toInstant(),
                rs.getLong("revision"),
                created == null ? Instant.now() : created.toInstant(),
                updated == null ? Instant.now() : updated.toInstant());
    }

    private String serialize(Object value) {
        if (value == null) return null;
        try {
            return json.writeValueAsString(value);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Sérialisation délégation A2A impossible", ex);
        }
    }

    private List<A2aTask.Artifact> deserializeArtifacts(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            return json.readValue(raw, new TypeReference<>() { });
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Artefacts A2A corrompus en base", ex);
        }
    }

    private A2aDelegationContext deserializeContext(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return json.readValue(raw, A2aDelegationContext.class);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Contexte de délégation A2A corrompu en base", ex);
        }
    }
}
