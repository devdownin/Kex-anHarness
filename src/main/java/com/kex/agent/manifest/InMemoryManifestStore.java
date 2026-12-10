// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Défaut mono-instance. Vide au démarrage : le rattrapage depuis le dépôt le remplit. */
public final class InMemoryManifestStore implements ManifestStore {

    static final Comparator<ReceivedManifest> NEWEST_FIRST = Comparator
            .comparing(ReceivedManifest::publishedAt).thenComparing(ReceivedManifest::receivedAt).reversed();

    private final Map<String, ReceivedManifest> manifests = new ConcurrentHashMap<>();

    private static String key(String componentId, String commit) {
        return componentId + "\n" + commit;
    }

    @Override
    public Optional<ReceivedManifest> find(String componentId, String commit) {
        return Optional.ofNullable(manifests.get(key(componentId, commit)));
    }

    @Override
    public List<ReceivedManifest> history(String componentId) {
        return manifests.values().stream()
                .filter(m -> m.componentId().equals(componentId))
                .sorted(NEWEST_FIRST)
                .toList();
    }

    @Override
    public List<ReceivedManifest> current() {
        return manifests.values().stream()
                .filter(m -> m.status() == ManifestStatus.PENDING)
                .sorted(Comparator.comparing(ReceivedManifest::componentId))
                .toList();
    }

    @Override
    public boolean insert(ReceivedManifest manifest) {
        return manifests.putIfAbsent(key(manifest.componentId(), manifest.commit()), manifest) == null;
    }

    @Override
    public void updateStatus(String componentId, String commit, ManifestStatus status) {
        manifests.computeIfPresent(key(componentId, commit), (k, m) -> m.withStatus(status));
    }
}
