// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Borne la lecture d'un corps de réponse HTTP dans le temps en fermant le flux à l'échéance.
 *
 * <p>Le délai d'un {@link java.net.http.HttpRequest} ne couvre que l'attente des en-têtes : une
 * fois ceux-ci reçus, un pair qui envoie son corps au compte-gouttes bloque le lecteur sans fin,
 * et le disjoncteur ne voit rien puisque l'appel ne revient jamais. Fermer le flux depuis un autre
 * thread débloque la lecture en cours par une {@link IOException} (vérifié sur le client du JDK 21).
 */
final class ReadDeadline implements AutoCloseable {

    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "kex-a2a-read-deadline");
        thread.setDaemon(true);
        return thread;
    });

    private final AtomicBoolean expired = new AtomicBoolean();
    private final ScheduledFuture<?> timer;

    private ReadDeadline(InputStream stream, Duration limit) {
        this.timer = TIMER.schedule(() -> {
            expired.set(true);
            try {
                stream.close();
            }
            catch (IOException ignored) {
                // Le lecteur reçoit déjà une erreur : rien à ajouter.
            }
        }, Math.max(1, limit.toMillis()), TimeUnit.MILLISECONDS);
    }

    static ReadDeadline arm(InputStream stream, Duration limit) {
        return new ReadDeadline(stream, limit);
    }

    /** Vrai si l'échéance a fermé le flux : l'erreur de lecture qui suit est un délai, pas une panne réseau. */
    boolean expired() {
        return expired.get();
    }

    @Override
    public void close() {
        timer.cancel(false);
    }
}
