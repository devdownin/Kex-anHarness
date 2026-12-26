// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalInt;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Suivi par session des éléments de contexte durable et documentaire déjà livrés au modèle
 * (déduplication {@code --delta} inspirée de Locira).
 *
 * <p>Évite de réinjecter à chaque tour plusieurs milliers de caractères inchangés (charte,
 * résumés vérifiés, documents de connaissance), tout en réinjectant automatiquement en clair dès
 * que le contenu change (empreinte SHA-256 différente) ou que {@link ContextCompactor} compacte
 * l'historique de la conversation.
 */
@Component
public final class SessionDeltaTracker {

    private final boolean enabled;
    private final Map<String, SessionState> sessions;
    private final MeterRegistry meters;

    @Autowired
    public SessionDeltaTracker(HarnessProperties properties, ObjectProvider<MeterRegistry> meters) {
        this(properties != null && properties.delta() != null && properties.delta().enabled(),
                properties != null && properties.delta() != null ? properties.delta().maxSessions() : 512,
                meters == null ? null : meters.getIfAvailable());
    }

    public SessionDeltaTracker(HarnessProperties properties) {
        this(properties, null);
    }

    public SessionDeltaTracker(boolean enabled, int maxSessions) {
        this(enabled, maxSessions, null);
    }

    public SessionDeltaTracker(boolean enabled, int maxSessions, MeterRegistry meters) {
        if (maxSessions < 1) {
            throw new IllegalArgumentException("maxSessions doit être >= 1");
        }
        this.enabled = enabled;
        this.meters = meters;
        this.sessions = new LinkedHashMap<>(Math.min(maxSessions, 64), 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, SessionState> eldest) {
                return size() > maxSessions;
            }
        };
    }

    public boolean enabled() {
        return enabled;
    }

    /** Démarre un nouveau tour pour {@code sessionScope} (clé déjà isolée par locataire et rôles). */
    public synchronized Turn beginTurn(String sessionScope) {
        if (!enabled || sessionScope == null || sessionScope.isBlank()) {
            return Turn.DISABLED;
        }
        SessionState state = sessions.computeIfAbsent(sessionScope, ignored -> new SessionState());
        state.turn++;
        return new Turn(this, sessionScope, state.turn);
    }

    /** Efface l'état delta d'une conversation (compaction, purge ou réinitialisation). */
    public synchronized void clear(String sessionScope) {
        if (sessionScope != null && sessions.remove(sessionScope) != null && meters != null) {
            Counter.builder("kex.harness.delta.clears")
                    .description("Réinitialisations de l'état delta (compaction ou purge de session)")
                    .register(meters)
                    .increment();
        }
    }

    synchronized int trackedSessions() {
        return sessions.size();
    }

    private synchronized OptionalInt checkOrRecord(String sessionScope, int turnNumber, String itemKey, String body) {
        SessionState state = sessions.get(sessionScope);
        if (state == null || itemKey == null || itemKey.isBlank() || body == null) {
            return OptionalInt.empty();
        }
        String hash = sha256(body);
        Delivery existing = state.deliveries.get(itemKey);
        if (existing != null && existing.sha256().equals(hash)) {
            if (meters != null) {
                Counter.builder("kex.harness.delta.blocks")
                        .description("Blocs de contexte évalués par la déduplication delta")
                        .tag("outcome", "omitted")
                        .register(meters)
                        .increment();
                Counter.builder("kex.harness.delta.chars.saved")
                        .description("Caractères de contexte économisés par la déduplication delta")
                        .register(meters)
                        .increment(body.length());
            }
            return OptionalInt.of(existing.turn());
        }
        state.deliveries.put(itemKey, new Delivery(hash, turnNumber));
        if (meters != null) {
            Counter.builder("kex.harness.delta.blocks")
                    .description("Blocs de contexte évalués par la déduplication delta")
                    .tag("outcome", "delivered")
                    .register(meters)
                    .increment();
        }
        return OptionalInt.empty();
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
    }

    private static final class SessionState {
        private int turn;
        private final Map<String, Delivery> deliveries = new LinkedHashMap<>();
    }

    private record Delivery(String sha256, int turn) {}

    /** Poignée d'un tour : vérifie chaque élément avant injection et collecte ceux dédupliqués. */
    public static final class Turn {
        static final Turn DISABLED = new Turn(null, null, 0);

        private final SessionDeltaTracker tracker;
        private final String scope;
        private final int number;

        private Turn(SessionDeltaTracker tracker, String scope, int number) {
            this.tracker = tracker;
            this.scope = scope;
            this.number = number;
        }

        public int number() {
            return number;
        }

        public OptionalInt checkOrRecord(String itemKey, String fullBody, Map<String, String> omittedCollector) {
            if (tracker == null || scope == null) {
                return OptionalInt.empty();
            }
            OptionalInt previous = tracker.checkOrRecord(scope, number, itemKey, fullBody);
            if (previous.isPresent() && omittedCollector != null) {
                omittedCollector.put(itemKey, fullBody);
            }
            return previous;
        }
    }
}
