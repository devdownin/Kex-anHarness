// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architecture;

import java.util.List;
import java.util.Optional;

/**
 * Les instantanés de graphe, un par identifiant. Revoir un ensemble de manifestes déjà vu (retour
 * arrière d'un composant) ne crée pas de doublon : l'instantané existant est daté à nouveau.
 */
public interface ArchitectureSnapshotStore {

    /** Insère, ou redate l'instantané de même identifiant. */
    void save(ArchitectureSnapshot snapshot);

    Optional<ArchitectureSnapshot> find(String id);

    /** Du plus récent au plus ancien, au plus {@code limit}. */
    List<ArchitectureSnapshot> recent(int limit);
}
