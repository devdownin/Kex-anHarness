// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.memory;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Actif sous le profil {@code shared-memory}, où {@code JdbcTemplate} existe déjà pour la mémoire
 * de conversation et l'audit. Schéma posé par {@code db/migration/V1__baseline.sql}, colonne
 * {@code owner} comprise — elle y arrive par un {@code ALTER TABLE ADD COLUMN IF NOT EXISTS},
 * seule façon de couvrir à la fois une base neuve et une base qui portait déjà la table sans elle.
 */
class JdbcMemoryRepository implements MemoryRepository {

    private final JdbcTemplate jdbcTemplate;
    private final int capacity;

    JdbcMemoryRepository(JdbcTemplate jdbcTemplate, int capacity) {
        this.jdbcTemplate = jdbcTemplate;
        this.capacity = capacity;
    }

    @Override
    public void add(MemoryEntry entry) {
        jdbcTemplate.update("""
                INSERT INTO kex_agent_memory (id, content, conversation_id, created_at, superseded_by, owner, superseded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
                entry.id(), entry.content(), entry.conversationId(), Timestamp.from(entry.createdAt()),
                entry.supersededBy(), entry.owner(),
                entry.supersededAt() == null ? null : Timestamp.from(entry.supersededAt()));
        // Une rétention filtrée à la lecture seule ne borne jamais la table : une instance qui
        // tourne des mois accumulerait des lignes qu'aucune fenêtre de lecture ne referait petites.
        jdbcTemplate.update("""
                DELETE FROM kex_agent_memory WHERE id NOT IN (
                  SELECT id FROM kex_agent_memory ORDER BY created_at DESC LIMIT ?)""",
                capacity);
    }

    @Override
    public boolean supersede(String id, String bySupersedingId) {
        return supersede(id, bySupersedingId, null);
    }

    @Override
    public boolean supersede(String id, String bySupersedingId, Instant supersededAt) {
        // `superseded_by IS NULL` dans le WHERE : un souvenir déjà remplacé ne se remarque pas, et
        // l'appelant doit pouvoir distinguer « marqué » de « identifiant inconnu ou déjà périmé ».
        return jdbcTemplate.update("""
                UPDATE kex_agent_memory SET superseded_by = ?, superseded_at = ?
                WHERE id = ? AND superseded_by IS NULL""",
                bySupersedingId, supersededAt == null ? null : Timestamp.from(supersededAt), id) > 0;
    }

    @Override
    public List<MemoryEntry> active(Instant since) {
        return jdbcTemplate.query("""
                SELECT id, content, conversation_id, created_at, superseded_by, owner, superseded_at
                FROM kex_agent_memory
                WHERE created_at >= ? AND superseded_by IS NULL ORDER BY created_at DESC""",
                JdbcMemoryRepository::mapRow,
                Timestamp.from(since));
    }

    @Override
    public List<MemoryEntry> activeAt(Instant since, Instant asOf) {
        Timestamp at = Timestamp.from(asOf);
        return jdbcTemplate.query("""
                SELECT id, content, conversation_id, created_at, superseded_by, owner, superseded_at
                FROM kex_agent_memory
                WHERE created_at >= ? AND created_at <= ?
                  AND (superseded_by IS NULL OR superseded_at > ?)
                ORDER BY created_at DESC""",
                JdbcMemoryRepository::mapRow,
                Timestamp.from(since), at, at);
    }

    @Override
    public Optional<MemoryEntry> forget(String id) {
        MemoryEntry entry;
        try {
            entry = jdbcTemplate.queryForObject("""
                    SELECT id, content, conversation_id, created_at, superseded_by, owner, superseded_at
                    FROM kex_agent_memory
                    WHERE id = ?""",
                    JdbcMemoryRepository::mapRow,
                    id);
        }
        catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
        jdbcTemplate.update("DELETE FROM kex_agent_memory WHERE id = ?", id);
        return Optional.of(entry);
    }

    private static MemoryEntry mapRow(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        Timestamp supersededAt = rs.getTimestamp("superseded_at");
        return new MemoryEntry(rs.getString("id"), rs.getString("content"),
                rs.getString("conversation_id"), rs.getTimestamp("created_at").toInstant(),
                rs.getString("superseded_by"), rs.getString("owner"),
                supersededAt == null ? null : supersededAt.toInstant());
    }
}
