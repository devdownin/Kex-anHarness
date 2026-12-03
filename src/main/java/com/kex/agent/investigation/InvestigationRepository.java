// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.List;
import java.util.Optional;

/**
 * Checkpoints des investigations. {@link #save} n'accepte une version que si elle succède à celle que
 * le dépôt tient : deux écrivains concurrents ne s'écrasent pas, le second est refusé.
 */
public interface InvestigationRepository {

    Optional<Investigation> find(String id);

    /** Investigation non terminale qui porte cette clé de déduplication (ADR-08), s'il y en a une. */
    Optional<Investigation> findOpen(String dedupKey);

    /** Investigations d'un locataire, les plus récentes d'abord. */
    List<Investigation> list(String tenant);

    /** @throws CheckpointConflictException si la version stockée n'est pas la précédente */
    void save(Investigation investigation);

    final class CheckpointConflictException extends IllegalStateException {
        public CheckpointConflictException(String id, long expected, long found) {
            super("Checkpoint concurrent pour " + id + " : version attendue " + expected + ", trouvée " + found);
        }
    }
}
