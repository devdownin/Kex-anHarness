// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Défaut mono-instance, borné : au-delà de {@code capacity}, les plus anciens sortent. */
final class InMemoryArchitectureSnapshotStore implements ArchitectureSnapshotStore {

    private final int capacity;
    private final Map<String, ArchitectureSnapshot> snapshots = new LinkedHashMap<>();

    InMemoryArchitectureSnapshotStore(int capacity) {
        this.capacity = capacity;
    }

    @Override
    public synchronized void save(ArchitectureSnapshot snapshot) {
        snapshots.remove(snapshot.id());
        snapshots.put(snapshot.id(), snapshot);
        while (snapshots.size() > capacity) {
            snapshots.remove(snapshots.keySet().iterator().next());
        }
    }

    @Override
    public synchronized Optional<ArchitectureSnapshot> find(String id) {
        return Optional.ofNullable(snapshots.get(id));
    }

    @Override
    public synchronized List<ArchitectureSnapshot> recent(int limit) {
        return snapshots.values().stream()
                .sorted(Comparator.comparing(ArchitectureSnapshot::takenAt).reversed())
                .limit(limit)
                .toList();
    }
}
