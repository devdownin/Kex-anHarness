// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Sous {@code shared-memory} : toutes les répliques voient les mêmes manifestes et le même état. */
final class JdbcManifestStore implements ManifestStore {

    private static final String COLUMNS = "component_id, commit_ref, system_name, content_hash, schema_version, "
            + "status, origin, location, signature, published_at, received_at, document";

    private final JdbcTemplate jdbcTemplate;

    JdbcManifestStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Optional<ReceivedManifest> find(String componentId, String commit) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM kex_argos_manifest WHERE component_id = ? AND commit_ref = ?",
                JdbcManifestStore::row, componentId, commit).stream().findFirst();
    }

    @Override
    public List<ReceivedManifest> history(String componentId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM kex_argos_manifest WHERE component_id = ? "
                + "ORDER BY published_at DESC, received_at DESC", JdbcManifestStore::row, componentId);
    }

    @Override
    public List<ReceivedManifest> current() {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM kex_argos_manifest WHERE status = ? ORDER BY component_id",
                JdbcManifestStore::row, ManifestStatus.PENDING.name());
    }

    @Override
    public boolean insert(ReceivedManifest m) {
        try {
            return jdbcTemplate.update("INSERT INTO kex_argos_manifest (" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    m.componentId(), m.commit(), m.system(), m.contentHash(), m.schemaVersion(), m.status().name(),
                    m.origin().name(), m.location(), m.signature(), Timestamp.from(m.publishedAt()),
                    Timestamp.from(m.receivedAt()), m.document()) == 1;
        } catch (DuplicateKeyException alreadyThere) {
            return false;
        }
    }

    @Override
    public void updateStatus(String componentId, String commit, ManifestStatus status) {
        jdbcTemplate.update("UPDATE kex_argos_manifest SET status = ? WHERE component_id = ? AND commit_ref = ?",
                status.name(), componentId, commit);
    }

    private static ReceivedManifest row(ResultSet rs, int rowNum) throws SQLException {
        return new ReceivedManifest(rs.getString("component_id"), rs.getString("system_name"), rs.getString("commit_ref"),
                rs.getString("content_hash"), rs.getString("schema_version"), ManifestStatus.valueOf(rs.getString("status")),
                ManifestOrigin.valueOf(rs.getString("origin")), rs.getString("location"), rs.getString("signature"),
                rs.getTimestamp("published_at").toInstant(), rs.getTimestamp("received_at").toInstant(),
                rs.getString("document"));
    }
}
