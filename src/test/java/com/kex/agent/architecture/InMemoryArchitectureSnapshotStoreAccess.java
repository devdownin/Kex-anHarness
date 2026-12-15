// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

/** Ouvre aux tests des autres paquets le magasin en mémoire et le déclencheur d'instantané. */
public final class InMemoryArchitectureSnapshotStoreAccess {

    private InMemoryArchitectureSnapshotStoreAccess() {
    }

    public static ArchitectureSnapshotStore create() {
        return new InMemoryArchitectureSnapshotStore(10);
    }
}
