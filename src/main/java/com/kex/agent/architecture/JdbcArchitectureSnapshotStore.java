// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

/** Sous {@code shared-memory}. L'instantané est gardé entier en JSON : on le relit, on ne l'interroge pas. */
final class JdbcArchitectureSnapshotStore implements ArchitectureSnapshotStore {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    JdbcArchitectureSnapshotStore(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void save(ArchitectureSnapshot snapshot) {
        String document = write(snapshot);
        Timestamp takenAt = Timestamp.from(snapshot.takenAt());
        int updated = jdbcTemplate.update("UPDATE kex_argos_architecture_snapshot SET taken_at = ?, document = ? WHERE id = ?",
                takenAt, document, snapshot.id());
        if (updated == 0) {
            try {
                jdbcTemplate.update("INSERT INTO kex_argos_architecture_snapshot (id, taken_at, document) VALUES (?,?,?)",
                        snapshot.id(), takenAt, document);
            } catch (org.springframework.dao.DuplicateKeyException race) {
                // Une autre réplique vient de l'insérer : même identifiant, même contenu.
            }
        }
    }

    @Override
    public Optional<ArchitectureSnapshot> find(String id) {
        return jdbcTemplate.query("SELECT document FROM kex_argos_architecture_snapshot WHERE id = ?",
                (rs, n) -> read(rs.getString(1)), id).stream().findFirst();
    }

    @Override
    public List<ArchitectureSnapshot> recent(int limit) {
        return jdbcTemplate.query("SELECT document FROM kex_argos_architecture_snapshot ORDER BY taken_at DESC LIMIT ?",
                (rs, n) -> read(rs.getString(1)), limit);
    }

    private String write(ArchitectureSnapshot snapshot) {
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Instantané non sérialisable", e);
        }
    }

    private ArchitectureSnapshot read(String document) {
        try {
            return objectMapper.readValue(document, ArchitectureSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Instantané stocké illisible", e);
        }
    }
}
