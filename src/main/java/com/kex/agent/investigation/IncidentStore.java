// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.List;

/** Stockage de la mémoire épisodique ; tout est lu et effacé dans un locataire. */
public interface IncidentStore {

    /** Écrit l'incident ; un second enregistrement de la même investigation est ignoré. */
    boolean save(IncidentRecord incident);

    List<IncidentRecord> list(String tenant);

    /** Efface un incident du locataire ; faux s'il n'existait pas. */
    boolean delete(String tenant, String incidentId);

    /** Efface les incidents clos avant {@code cutoff}, tous locataires ; rend combien. */
    int purgeBefore(Instant cutoff);
}
