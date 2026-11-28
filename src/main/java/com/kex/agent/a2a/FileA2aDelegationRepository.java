// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Dépôt fichier/mémoire des délégations A2A (mono-instance).
 *
 * <p>Écriture atomique en JSON sur disque si {@code path} est fourni ; en mémoire sinon.
 */
public final class FileA2aDelegationRepository implements A2aDelegationRepository {

    private final ObjectMapper json;
    private final Path path;
    private final Map<String, A2aDelegationRecord> records = new ConcurrentHashMap<>();

    public FileA2aDelegationRepository(ObjectMapper json, Path path) {
        this.json = json;
        this.path = path;
        if (path != null && Files.exists(path)) {
            loadFromDisk();
        }
    }

    @Override
    public List<A2aDelegationRecord> list(String owner) {
        if (owner == null) return List.of();
        return records.values().stream()
                .filter(r -> owner.equals(r.owner()))
                .sorted(Comparator.comparing(A2aDelegationRecord::updatedAt).reversed())
                .toList();
    }

    @Override
    public Optional<A2aDelegationRecord> findById(String owner, String id) {
        if (owner == null || id == null) return Optional.empty();
        A2aDelegationRecord found = records.get(key(owner, id));
        return Optional.ofNullable(found);
    }

    @Override
    public Optional<A2aDelegationRecord> findByIdempotencyKey(String owner, String idempotencyKey) {
        if (owner == null || idempotencyKey == null) return Optional.empty();
        return records.values().stream()
                .filter(r -> owner.equals(r.owner()) && idempotencyKey.equals(r.idempotencyKey()))
                .findFirst();
    }

    @Override
    public synchronized void create(A2aDelegationRecord record) {
        if (findByIdempotencyKey(record.owner(), record.idempotencyKey()).isPresent()) {
            throw new IllegalStateException("Clé d'idempotence déjà enregistrée : " + record.idempotencyKey());
        }
        records.put(key(record.owner(), record.id()), record);
        persistIfConfigured();
    }

    @Override
    public synchronized boolean replace(A2aDelegationRecord record, long expectedRevision) {
        String k = key(record.owner(), record.id());
        A2aDelegationRecord current = records.get(k);
        if (current == null || current.revision() != expectedRevision) {
            return false;
        }
        records.put(k, record);
        persistIfConfigured();
        return true;
    }

    private static String key(String owner, String id) {
        return owner + '\0' + id;
    }

    private void loadFromDisk() {
        try {
            StoredDelegations stored = json.readValue(Files.readString(path, StandardCharsets.UTF_8),
                    StoredDelegations.class);
            if (stored.records() != null) {
                stored.records().forEach(r -> records.put(key(r.owner(), r.id()), r));
            }
        }
        catch (IOException ex) {
            throw new IllegalStateException("Impossible de lire les délégations A2A depuis " + path, ex);
        }
    }

    private void persistIfConfigured() {
        if (path == null) return;
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = Files.createTempFile(parent, ".a2a-delegations-", ".tmp");
            try {
                Files.writeString(tmp, json.writeValueAsString(new StoredDelegations(1, List.copyOf(records.values()))),
                        StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                }
                catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            finally {
                Files.deleteIfExists(tmp);
            }
        }
        catch (IOException ex) {
            throw new IllegalStateException("Impossible d'enregistrer les délégations A2A dans " + path, ex);
        }
    }

    private record StoredDelegations(int version, List<A2aDelegationRecord> records) {
    }
}
