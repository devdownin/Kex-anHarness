// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.Locale;

/**
 * États normatifs de tâche de la spécification A2A v1.0.1 (26 mai 2026).
 *
 * <p>Un état inconnu ou absent vaut toujours {@link #TASK_STATE_UNSPECIFIED} et se traduit en
 * {@code PARTIAL}/{@code UNKNOWN} côté Kex — jamais en succès.
 */
public enum A2aTaskState {
    TASK_STATE_SUBMITTED,
    TASK_STATE_WORKING,
    TASK_STATE_INPUT_REQUIRED,
    TASK_STATE_AUTH_REQUIRED,
    TASK_STATE_COMPLETED,
    TASK_STATE_FAILED,
    TASK_STATE_CANCELED,
    TASK_STATE_REJECTED,
    TASK_STATE_UNSPECIFIED;

    public static A2aTaskState fromProtocol(String raw) {
        if (raw == null || raw.isBlank()) {
            return TASK_STATE_UNSPECIFIED;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if (!normalized.startsWith("TASK_STATE_")) {
            normalized = "TASK_STATE_" + normalized;
        }
        try {
            return A2aTaskState.valueOf(normalized);
        }
        catch (IllegalArgumentException ex) {
            return TASK_STATE_UNSPECIFIED;
        }
    }

    public boolean isTerminal() {
        return switch (this) {
            case TASK_STATE_COMPLETED, TASK_STATE_FAILED, TASK_STATE_CANCELED, TASK_STATE_REJECTED -> true;
            default -> false;
        };
    }

    /** Correspondance avec le statut d'exécution Kex (WorkspaceRequest / DurableTask). */
    public String toKexStatus() {
        return switch (this) {
            case TASK_STATE_SUBMITTED, TASK_STATE_WORKING -> "RUNNING";
            case TASK_STATE_INPUT_REQUIRED, TASK_STATE_AUTH_REQUIRED -> "NEEDS_INPUT";
            case TASK_STATE_COMPLETED -> "COMPLETE";
            case TASK_STATE_FAILED, TASK_STATE_REJECTED -> "ERROR";
            case TASK_STATE_CANCELED -> "INTERRUPTED";
            case TASK_STATE_UNSPECIFIED -> "PARTIAL";
        };
    }
}
