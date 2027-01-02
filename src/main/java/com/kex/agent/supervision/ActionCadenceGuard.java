// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Garde-fou de cadence par service : une seule action en cours à la fois par {@code processId},
 * délai de refroidissement ({@code cooldown}) et plafond horaire ({@code maxPerHour}) par couple
 * {@code (processId, capability)}.
 */
final class ActionCadenceGuard {

    private static final Duration ONE_HOUR = Duration.ofHours(1);

    private record Key(String processId, Capability capability) { }

    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final Map<Key, Deque<Instant>> history = new ConcurrentHashMap<>();

    /**
     * Tente de réserver l'exécution pour {@code (processId, capability)} à l'instant {@code now}.
     * Retourne un motif de refus non vide si une action est déjà en cours sur ce service, si le
     * délai de refroidissement court encore ou si le plafond horaire est atteint.
     */
    Optional<String> tryAcquire(String processId, Capability capability, Duration cooldown, int maxPerHour, Instant now) {
        if (processId == null || processId.isBlank() || capability == null) {
            return Optional.empty();
        }
        if (!inFlight.add(processId)) {
            return Optional.of("Une action est déjà en cours d'exécution sur le processus " + processId);
        }
        Key key = new Key(processId, capability);
        Deque<Instant> timestamps = history.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            Instant hourAgo = now.minus(ONE_HOUR);
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(hourAgo)) {
                timestamps.removeFirst();
            }
            if (cooldown != null && !cooldown.isZero() && !cooldown.isNegative() && !timestamps.isEmpty()) {
                Instant last = timestamps.peekLast();
                Duration elapsed = Duration.between(last, now);
                if (elapsed.compareTo(cooldown) < 0) {
                    inFlight.remove(processId);
                    long remainingSec = Math.max(1L, cooldown.minus(elapsed).toSeconds());
                    return Optional.of("Délai de refroidissement actif sur " + processId + " ("
                            + remainingSec + " s restantes)");
                }
            }
            if (maxPerHour > 0 && timestamps.size() >= maxPerHour) {
                inFlight.remove(processId);
                return Optional.of("Plafond horaire atteint sur " + processId + " ("
                        + maxPerHour + " exécution(s)/heure pour " + capability + ")");
            }
            timestamps.addLast(now);
        }
        return Optional.empty();
    }

    void release(String processId) {
        if (processId != null) {
            inFlight.remove(processId);
        }
    }
}
