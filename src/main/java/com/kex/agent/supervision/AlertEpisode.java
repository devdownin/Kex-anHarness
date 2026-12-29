// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.List;

/**
 * Une alerte de son ouverture à sa résolution. Le même symptôme qui revient après avoir été résolu
 * ouvre un nouvel épisode : ni son ancienneté ni son responsable ne se reportent d'un incident clos.
 *
 * @param alertId      identité de l'{@link Alert} affichée tant que l'épisode est ouvert
 * @param statusAt     depuis quand il est dans cet état
 * @param statusReason ce qui a fait conclure le cycle, ou l'en a empêché
 * @param owner        qui s'en occupe, {@code null} si personne ; l'acteur authentifié, comme à l'audit
 * @param notes        du plus ancien au plus récent
 */
public record AlertEpisode(String id, String alertId, String processId, String processName, String title,
                           ProcessState severity, Instant openedAt, Instant lastSeenAt, int occurrences,
                           AlertStatus status, Instant statusAt, String statusReason,
                           List<Observation> observations, String owner, List<AlertNote> notes) {

    public AlertEpisode {
        observations = observations == null ? List.of() : List.copyOf(observations);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    /** Le symptôme revu par un cycle. La gravité garde la pire atteinte, le titre et les mesures suivent. */
    AlertEpisode seen(Anomaly anomaly) {
        ProcessState worst = severity == ProcessState.ERROR ? severity : anomaly.severity();
        return new AlertEpisode(id, alertId, processId, anomaly.processName(), anomaly.title(), worst, openedAt,
                anomaly.detectedAt(), occurrences + 1, AlertStatus.ACTIVE,
                status == AlertStatus.ACTIVE ? statusAt : anomaly.detectedAt(), null, anomaly.observations(),
                owner, notes);
    }

    AlertEpisode become(AlertStatus next, String reason, Instant at) {
        return new AlertEpisode(id, alertId, processId, processName, title, severity, openedAt, lastSeenAt,
                occurrences, next, status == next ? statusAt : at, reason, observations, owner, notes);
    }

    AlertEpisode followed(String nextOwner, AlertNote note) {
        List<AlertNote> all = new java.util.ArrayList<>(notes);
        all.add(note);
        return new AlertEpisode(id, alertId, processId, processName, title, severity, openedAt, lastSeenAt,
                occurrences, status, statusAt, statusReason, observations, nextOwner, all);
    }

    AlertEpisode withNotes(List<AlertNote> all) {
        return new AlertEpisode(id, alertId, processId, processName, title, severity, openedAt, lastSeenAt,
                occurrences, status, statusAt, statusReason, observations, owner, all);
    }

    AlertHandling handling() {
        AlertNote last = notes.isEmpty() ? null : notes.getLast();
        // Le relais ne se lit que s'il attend encore quelqu'un : pris, il appartient à l'historique.
        AlertNote relay = owner != null ? null : notes.stream()
                .filter(note -> note.kind() != AlertNote.Kind.NOTE).reduce((first, second) -> second)
                .filter(note -> note.kind() == AlertNote.Kind.HANDOVER).orElse(null);
        return new AlertHandling(id, owner, relay, last, notes.size());
    }
}
