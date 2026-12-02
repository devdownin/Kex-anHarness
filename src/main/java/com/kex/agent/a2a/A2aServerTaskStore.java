// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.Optional;

/**
 * Tâches reçues par le serveur A2A, strictement isolées par locataire.
 *
 * <p>Une tâche terminale ne change plus d'état : {@link #complete} et {@link #cancel} ne
 * remplacent qu'une tâche active. C'est ce qui empêche la fin d'une exécution d'écraser une
 * annulation arrivée pendant qu'elle tournait — l'annulation était perdue, et la tâche revenait
 * {@code COMPLETED} au client qui venait de l'annuler.
 *
 * <p>En mémoire hors profil {@code shared-memory} ; en base sous ce profil, où une annulation reçue
 * par une réplique doit atteindre la tâche lancée par une autre.
 */
public interface A2aServerTaskStore {

    /** Enregistre une tâche nouvelle. Refuse ({@link A2aServerBusyException}) si le locataire n'a plus de place. */
    void create(String tenant, A2aTask task);

    /** Remplace la tâche si elle est encore active ; rend l'état retenu, celui d'une annulation le cas échéant. */
    A2aTask complete(String tenant, A2aTask task);

    Optional<A2aTask> find(String tenant, String taskId);

    /** Annule une tâche active ; une tâche déjà terminale est rendue telle quelle. */
    Optional<A2aTask> cancel(String tenant, String taskId, String canceledAt, String reason);

    static A2aServerTaskStore inMemory(int maxTasksPerTenant) {
        return new InMemoryA2aServerTaskStore(maxTasksPerTenant);
    }

    static A2aTask canceled(A2aTask current, String canceledAt, String reason) {
        return new A2aTask(current.id(), current.contextId(), A2aTaskState.TASK_STATE_CANCELED, reason,
                current.artifacts(), canceledAt, current.remoteAgentId());
    }
}
