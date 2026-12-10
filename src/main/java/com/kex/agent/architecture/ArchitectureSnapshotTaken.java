// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import com.kex.agent.manifest.ReceivedManifest;

/**
 * Publié après l'instantané qu'un manifeste neuf a déclenché : la configuration de la supervision
 * propose à partir de ce manifeste, avec les écarts que l'instantané y relève.
 */
public record ArchitectureSnapshotTaken(ArchitectureSnapshot snapshot, ReceivedManifest trigger) {
}
