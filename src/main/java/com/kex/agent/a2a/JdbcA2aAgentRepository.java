// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Dépôt JDBC du registre A2A, actif uniquement sous le profil {@code shared-memory}.
 *
 * <p>Compatible PostgreSQL et H2 (tests via {@code FlywayTestSchema}).
 */
public final class JdbcA2aAgentRepository implements A2aAgentRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public JdbcA2aAgentRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public List<A2aAgentRecord> findAll() {
        return jdbc.query("""
                SELECT id, name, description, endpoint, origin, trust_level, approved, enabled,
                       allowed_skills, bearer_token, protocol_version, agent_card_json,
                       card_fetched_at, card_fingerprint, updated_at
                FROM kex_a2a_agents
                ORDER BY id
                """, this::mapRow);
    }

    @Override
    public Optional<A2aAgentRecord> findById(String id) {
        if (id == null) return Optional.empty();
        List<A2aAgentRecord> rows = jdbc.query("""
                SELECT id, name, description, endpoint, origin, trust_level, approved, enabled,
                       allowed_skills, bearer_token, protocol_version, agent_card_json,
                       card_fetched_at, card_fingerprint, updated_at
                FROM kex_a2a_agents
                WHERE id = ?
                """, this::mapRow, id);
        return rows.stream().findFirst();
    }

    @Override
    public void save(A2aAgentRecord record) {
        String skills = record.allowedSkills().stream().sorted().collect(Collectors.joining(","));
        String cardJson = serializeCard(record.agentCard());
        Timestamp fetchedAt = record.cardFetchedAt() == null ? null : Timestamp.from(record.cardFetchedAt());
        Timestamp updatedAt = Timestamp.from(record.updatedAt());

        int updated = jdbc.update("""
                UPDATE kex_a2a_agents
                SET name = ?, description = ?, endpoint = ?, origin = ?, trust_level = ?,
                    approved = ?, enabled = ?, allowed_skills = ?, bearer_token = ?,
                    protocol_version = ?, agent_card_json = ?, card_fetched_at = ?,
                    card_fingerprint = ?, updated_at = ?
                WHERE id = ?
                """,
                record.name(), record.description(), record.endpoint(), record.origin().name(),
                record.trustLevel().name(), record.approved(), record.enabled(), skills,
                record.bearerToken(), record.protocolVersion(), cardJson, fetchedAt,
                record.cardFingerprint(), updatedAt, record.id());

        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO kex_a2a_agents (
                        id, name, description, endpoint, origin, trust_level, approved, enabled,
                        allowed_skills, bearer_token, protocol_version, agent_card_json,
                        card_fetched_at, card_fingerprint, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    record.id(), record.name(), record.description(), record.endpoint(),
                    record.origin().name(), record.trustLevel().name(), record.approved(),
                    record.enabled(), skills, record.bearerToken(), record.protocolVersion(),
                    cardJson, fetchedAt, record.cardFingerprint(), updatedAt);
        }
    }

    @Override
    public boolean deleteById(String id) {
        return id != null && jdbc.update("DELETE FROM kex_a2a_agents WHERE id = ?", id) > 0;
    }

    private A2aAgentRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
        String rawSkills = rs.getString("allowed_skills");
        Set<String> skills = (rawSkills == null || rawSkills.isBlank()) ? Set.of()
                : Arrays.stream(rawSkills.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                        .collect(Collectors.toUnmodifiableSet());
        Timestamp fetched = rs.getTimestamp("card_fetched_at");
        Timestamp updated = rs.getTimestamp("updated_at");
        return new A2aAgentRecord(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("endpoint"),
                A2aAgentRecord.Origin.valueOf(rs.getString("origin")),
                A2aAgentRecord.TrustLevel.valueOf(rs.getString("trust_level")),
                rs.getBoolean("approved"),
                rs.getBoolean("enabled"),
                skills,
                rs.getString("bearer_token"),
                rs.getString("protocol_version"),
                deserializeCard(rs.getString("agent_card_json")),
                fetched == null ? null : fetched.toInstant(),
                rs.getString("card_fingerprint"),
                updated == null ? Instant.now() : updated.toInstant());
    }

    private String serializeCard(A2aAgentCard card) {
        if (card == null) return null;
        try {
            return json.writeValueAsString(card);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Impossible de sérialiser l'Agent Card A2A", ex);
        }
    }

    private A2aAgentCard deserializeCard(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return json.readValue(raw, A2aAgentCard.class);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Agent Card A2A corrompue en base", ex);
        }
    }
}
