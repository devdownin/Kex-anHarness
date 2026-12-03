// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Checkpoints partagés entre répliques (profil {@code shared-memory}, migration {@code V16}). Le
 * document entier est stocké en JSON ; les colonnes à côté ne servent qu'à chercher et à garantir.
 * Une mise à jour ne passe que sur la version précédente, et l'index unique sur l'empreinte de la clé
 * de déduplication refuse une seconde investigation ouverte pour la même alerte, même ouverte au même
 * instant par une autre réplique.
 */
public final class JdbcInvestigationRepository implements InvestigationRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcInvestigationRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper.copy().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Override
    public Optional<Investigation> find(String id) {
        return jdbc.query("SELECT document FROM kex_investigations WHERE id = ?", (rs, row) -> read(rs.getString(1)), id)
                .stream().findFirst();
    }

    @Override
    public Optional<Investigation> findOpen(String dedupKey) {
        return jdbc.query("SELECT document FROM kex_investigations WHERE open_dedup_hash = ?",
                (rs, row) -> read(rs.getString(1)), hash(dedupKey)).stream().findFirst();
    }

    @Override
    public List<Investigation> list(String tenant) {
        return jdbc.query("SELECT document FROM kex_investigations WHERE tenant = ? ORDER BY created_at DESC",
                (rs, row) -> read(rs.getString(1)), tenant);
    }

    @Override
    public void save(Investigation investigation) {
        String openHash = investigation.state().isTerminal() ? null : hash(investigation.dedupKey());
        Timestamp updated = Timestamp.from(investigation.updatedAt());
        if (investigation.version() == 0) {
            try {
                jdbc.update("""
                        INSERT INTO kex_investigations (id, tenant, dedup_key, open_dedup_hash, state, version, document,
                                                        created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, investigation.id(), investigation.tenant(), investigation.dedupKey(), openHash,
                        investigation.state().name(), 0L, write(investigation), Timestamp.from(investigation.createdAt()),
                        updated);
            }
            catch (DuplicateKeyException ex) {
                throw new CheckpointConflictException(investigation.id(), -1, currentVersion(investigation));
            }
            return;
        }
        int rows = jdbc.update("""
                UPDATE kex_investigations SET open_dedup_hash = ?, state = ?, version = ?, document = ?, updated_at = ?
                WHERE id = ? AND tenant = ? AND version = ?
                """, openHash, investigation.state().name(), investigation.version(), write(investigation), updated,
                investigation.id(), investigation.tenant(), investigation.version() - 1);
        if (rows != 1) {
            throw new CheckpointConflictException(investigation.id(), investigation.version() - 1,
                    find(investigation.id()).map(Investigation::version).orElse(-1L));
        }
    }

    /** Version de l'investigation qui occupe déjà l'identifiant ou la clé ouverte, pour le message. */
    private long currentVersion(Investigation investigation) {
        return find(investigation.id()).or(() -> findOpen(investigation.dedupKey())).map(Investigation::version)
                .orElse(-1L);
    }

    private String write(Investigation investigation) {
        try {
            return mapper.writeValueAsString(investigation);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Checkpoint d'investigation non sérialisable", ex);
        }
    }

    private Investigation read(String document) {
        try {
            return mapper.readValue(document, Investigation.class);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Checkpoint d'investigation illisible", ex);
        }
    }

    static String hash(String dedupKey) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(dedupKey.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
    }
}
