// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stockage borné et strictement isolé par locataire des tâches reçues par le serveur A2A.
 *
 * <p>Un locataire ne peut jamais lire ni annuler une tâche appartenant à un autre locataire.
 */
public final class A2aServerTaskStore {

    private final int maxTasksPerTenant;
    private final Map<String, Map<String, A2aTask>> tasksByTenant = new ConcurrentHashMap<>();

    public A2aServerTaskStore(int maxTasksPerTenant) {
        this.maxTasksPerTenant = Math.max(1, maxTasksPerTenant);
    }

    public void put(String tenant, A2aTask task) {
        Map<String, A2aTask> bucket = tasksByTenant.computeIfAbsent(tenant, ignored -> new LinkedHashMap<>());
        synchronized (bucket) {
            bucket.put(task.id(), task);
            while (bucket.size() > maxTasksPerTenant) {
                String oldestKey = bucket.keySet().iterator().next();
                bucket.remove(oldestKey);
            }
        }
    }

    public Optional<A2aTask> find(String tenant, String taskId) {
        if (tenant == null || taskId == null || taskId.isBlank()) return Optional.empty();
        Map<String, A2aTask> bucket = tasksByTenant.get(tenant);
        if (bucket == null) return Optional.empty();
        synchronized (bucket) {
            return Optional.ofNullable(bucket.get(taskId));
        }
    }

    public Optional<A2aTask> cancel(String tenant, String taskId, String canceledAt) {
        if (tenant == null || taskId == null || taskId.isBlank()) return Optional.empty();
        Map<String, A2aTask> bucket = tasksByTenant.get(tenant);
        if (bucket == null) return Optional.empty();
        synchronized (bucket) {
            A2aTask current = bucket.get(taskId);
            if (current == null) return Optional.empty();
            if (current.state().isTerminal()) return Optional.of(current);
            A2aTask canceled = new A2aTask(current.id(), current.contextId(), A2aTaskState.TASK_STATE_CANCELED,
                    "Tâche annulée à la demande du client", current.artifacts(), canceledAt, current.remoteAgentId());
            bucket.put(taskId, canceled);
            return Optional.of(canceled);
        }
    }
}
