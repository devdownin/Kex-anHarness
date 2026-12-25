// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.List;

/**
 * Les derniers cycles et ce que chacun a relevé de chaque processus, du plus ancien au plus récent :
 * de quoi aligner tous les processus sur les mêmes colonnes en un seul appel, là où
 * {@link SupervisionService#processHistory} n'en décrit qu'un.
 */
public record SupervisionHistory(List<CyclePoint> cycles, List<ProcessSeries> processes) {

    /**
     * @param measured          {@code false} quand le cycle n'a rien relevé — échec, budget épuisé
     * @param anomaliesDetected {@code null} quand le cycle n'a rien relevé : un zéro le ferait
     *                          passer pour un cycle sain
     */
    public record CyclePoint(String id, Instant at, long durationMillis, boolean measured,
                             Integer anomaliesDetected, String failure) {
    }

    /** Un cycle absent de {@code points} n'a pas relevé ce processus ; il n'est pas comblé ici. */
    public record ProcessSeries(String processId, List<ProcessHistoryPoint> points) {
    }
}
