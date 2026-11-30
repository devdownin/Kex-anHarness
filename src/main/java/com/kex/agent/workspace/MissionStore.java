// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.workspace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.memory.DurableFiles;
import com.kex.agent.workspace.MissionModels.MissionRecord;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Stockage des missions guidées : fichiers JSON par locataire en mono-instance, ou table
 * {@code kex_workspace_mission} dans le profil {@code shared-memory}.
 */
public final class MissionStore {
    private static final String UUID_PATTERN = "[a-f0-9-]{36}";

    private final ObjectMapper mapper;
    private final Path directory;
    private final JdbcTemplate jdbc;

    public MissionStore(ObjectMapper mapper, Path directory) {
        this.mapper = Objects.requireNonNull(mapper);
        this.directory = Objects.requireNonNull(directory);
        this.jdbc = null;
    }

    public MissionStore(ObjectMapper mapper, JdbcTemplate jdbc) {
        this.mapper = Objects.requireNonNull(mapper);
        this.jdbc = Objects.requireNonNull(jdbc);
        this.directory = null;
    }

    public synchronized Optional<MissionRecord> find(String tenant, String id) {
        if (id == null || !id.matches(UUID_PATTERN)) {
            return Optional.empty();
        }
        if (jdbc != null) {
            return jdbc.query("SELECT payload FROM kex_workspace_mission WHERE tenant = ? AND id = ?",
                    (rs, row) -> read(rs.getString(1)), tenant, id).stream().findFirst();
        }
        return Optional.ofNullable(new DurableFiles(mapper, path(tenant, id)).read(MissionRecord.class, null));
    }

    public synchronized List<MissionRecord> list(String tenant) {
        if (jdbc != null) {
            return jdbc.query(
                    "SELECT payload FROM kex_workspace_mission WHERE tenant = ? ORDER BY updated_at DESC, id DESC LIMIT 100",
                    (rs, row) -> read(rs.getString(1)), tenant);
        }
        Path bucket = bucket(tenant);
        if (!Files.exists(bucket)) {
            return List.of();
        }
        try (var files = Files.list(bucket)) {
            return files.filter(p -> p.getFileName().toString().matches(UUID_PATTERN + "\\.json"))
                    .map(p -> new DurableFiles(mapper, p).read(MissionRecord.class, null))
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparing(MissionRecord::updatedAt).reversed())
                    .limit(100)
                    .toList();
        }
        catch (IOException ex) {
            throw new IllegalStateException("Historique des missions indisponible", ex);
        }
    }

    public synchronized void save(MissionRecord record) {
        if (record == null || record.id() == null || !record.id().matches(UUID_PATTERN)) {
            throw new IllegalArgumentException("Identifiant de mission invalide");
        }
        if (jdbc != null) {
            int updated = jdbc.update(
                    "UPDATE kex_workspace_mission SET updated_at = ?, payload = ? WHERE tenant = ? AND id = ?",
                    Timestamp.from(record.updatedAt()), json(record), record.tenant(), record.id());
            if (updated == 0) {
                jdbc.update(
                        "INSERT INTO kex_workspace_mission (id, tenant, updated_at, payload) VALUES (?, ?, ?, ?)",
                        record.id(), record.tenant(), Timestamp.from(record.updatedAt()), json(record));
            }
            return;
        }
        new DurableFiles(mapper, path(record.tenant(), record.id())).write(record);
    }

    private Path bucket(String tenant) {
        return directory.resolve(tenantKey(tenant));
    }

    private Path path(String tenant, String id) {
        return bucket(tenant).resolve(id + ".json");
    }

    private static String tenantKey(String tenant) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((tenant == null ? "" : tenant).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String json(MissionRecord record) {
        try {
            return mapper.writeValueAsString(record);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Mission non sérialisable", ex);
        }
    }

    private MissionRecord read(String value) {
        try {
            return mapper.readValue(value, MissionRecord.class);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Mission persistée invalide", ex);
        }
    }
}
