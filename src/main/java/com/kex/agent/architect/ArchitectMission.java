// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Instant;
import java.util.Map;

/**
 * L'état d'une mission tel que l'agent le connaît. L'avancement détaillé vient d'Argos Architect, qui le
 * garde dans le dossier de sortie : c'est lui qui permet la reprise, même après un redémarrage de l'agent.
 *
 * @param progress ce qu'Argos Architect a répondu de l'avancement, jamais recalculé ici
 * @param message  pourquoi la mission s'est arrêtée, {@code null} tant qu'elle avance
 */
public record ArchitectMission(String id, String source, String outputDir, String actor, Status status, String phase,
                               String title, int steps, Map<String, Object> progress, String message,
                               Instant startedAt, Instant updatedAt) {

    public enum Status { RUNNING, DONE, STOPPED, FAILED }

    /** @param budgetUsd {@code null} : le défaut d'Argos Architect */
    public record Request(String source, String outputDir, String ref, String depth, Double budgetUsd) {
    }
}
