// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.util.List;
import java.util.Optional;

/**
 * Les manifestes reçus, un par couple (composant, commit) : un commit n'a qu'un contrat. En mémoire
 * par défaut (le rattrapage relit le dépôt à chaque démarrage), en base sous {@code shared-memory}.
 */
public interface ManifestStore {

    Optional<ReceivedManifest> find(String componentId, String commit);

    /** Tous les manifestes du composant, du plus récemment publié au plus ancien. */
    List<ReceivedManifest> history(String componentId);

    /** Le manifeste {@link ManifestStatus#PENDING} de chaque composant. */
    List<ReceivedManifest> current();

    /**
     * Insère un manifeste neuf. Rend {@code false} si le couple (composant, commit) existe déjà :
     * deux répliques qui reçoivent le même événement n'en gardent qu'un.
     */
    boolean insert(ReceivedManifest manifest);

    void updateStatus(String componentId, String commit, ManifestStatus status);
}
