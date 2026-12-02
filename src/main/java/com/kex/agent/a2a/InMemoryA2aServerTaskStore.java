// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Tâches du serveur A2A en mémoire (mono-instance), bornées par locataire. */
final class InMemoryA2aServerTaskStore implements A2aServerTaskStore {

    private final int maxTasksPerTenant;
    private final Map<String, Map<String, A2aTask>> tasksByTenant = new ConcurrentHashMap<>();

    InMemoryA2aServerTaskStore(int maxTasksPerTenant) {
        this.maxTasksPerTenant = Math.max(1, maxTasksPerTenant);
    }

    @Override
    public void create(String tenant, A2aTask task) {
        Map<String, A2aTask> bucket = tasksByTenant.computeIfAbsent(tenant, ignored -> new LinkedHashMap<>());
        synchronized (bucket) {
            // On oublie d'abord les plus anciennes tâches terminées ; une tâche active n'est jamais
            // évincée, sans quoi son exécution continuerait sans que personne ne puisse la lire.
            Iterator<A2aTask> oldest = bucket.values().iterator();
            while (bucket.size() >= maxTasksPerTenant && oldest.hasNext()) {
                if (oldest.next().state().isTerminal()) oldest.remove();
            }
            if (bucket.size() >= maxTasksPerTenant) {
                throw new A2aServerBusyException("Trop de tâches A2A actives pour ce locataire (" + maxTasksPerTenant + ")");
            }
            bucket.put(task.id(), task);
        }
    }

    @Override
    public A2aTask complete(String tenant, A2aTask task) {
        Map<String, A2aTask> bucket = tasksByTenant.computeIfAbsent(tenant, ignored -> new LinkedHashMap<>());
        synchronized (bucket) {
            A2aTask current = bucket.get(task.id());
            if (current != null && current.state().isTerminal()) return current;
            bucket.put(task.id(), task);
            return task;
        }
    }

    @Override
    public Optional<A2aTask> find(String tenant, String taskId) {
        if (tenant == null || taskId == null || taskId.isBlank()) return Optional.empty();
        Map<String, A2aTask> bucket = tasksByTenant.get(tenant);
        if (bucket == null) return Optional.empty();
        synchronized (bucket) {
            return Optional.ofNullable(bucket.get(taskId));
        }
    }

    @Override
    public Optional<A2aTask> cancel(String tenant, String taskId, String canceledAt, String reason) {
        if (tenant == null || taskId == null || taskId.isBlank()) return Optional.empty();
        Map<String, A2aTask> bucket = tasksByTenant.get(tenant);
        if (bucket == null) return Optional.empty();
        synchronized (bucket) {
            A2aTask current = bucket.get(taskId);
            if (current == null) return Optional.empty();
            if (current.state().isTerminal()) return Optional.of(current);
            A2aTask canceled = A2aServerTaskStore.canceled(current, canceledAt, reason);
            bucket.put(taskId, canceled);
            return Optional.of(canceled);
        }
    }
}
