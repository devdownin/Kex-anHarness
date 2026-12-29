// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.springframework.ai.chat.model.ToolContext;

/**
 * L'avancement qu'un serveur MCP annonce pendant un appel ({@code notifications/progress}).
 *
 * <p>Un serveur n'en envoie qu'à un appel qui porte un jeton, et la notification arrive sur le client,
 * partagé par tous les échanges : le jeton est ce qui la ramène au bon. Tiré au hasard à chaque appel et
 * oublié à sa fin, il ne laisse ni un serveur lent écrire dans l'échange suivant, ni un serveur bavard
 * viser celui d'un autre.
 */
public final class ToolProgress {

    /** Clé dans le ToolContext ; le préfixe {@code kex.} la tient hors du {@code _meta} envoyé tel quel. */
    public static final String CONTEXT_KEY = "kex.progress-token";

    /** La clé du protocole, dans {@code _meta}. */
    public static final String META_KEY = "progressToken";

    private static final Map<String, Consumer<Update>> LISTENERS = new ConcurrentHashMap<>();

    private ToolProgress() { }

    /** @param total {@code null} quand le serveur ne sait pas combien il reste */
    public record Update(double progress, Double total, String message) { }

    /** Un appel suivi, à fermer à sa fin ; sans écouteur, rien n'est demandé au serveur. */
    public static final class Scope implements AutoCloseable {

        private final String token;

        private Scope(Consumer<Update> listener) {
            token = listener == null ? null : UUID.randomUUID().toString();
            if (token != null) LISTENERS.put(token, listener);
        }

        /** Le contexte de l'appel, avec son jeton. */
        public ToolContext in(ToolContext context) {
            if (token == null || context == null) return context;
            Map<String, Object> entries = new HashMap<>(context.getContext());
            entries.put(CONTEXT_KEY, token);
            return new ToolContext(entries);
        }

        @Override
        public void close() {
            if (token != null) LISTENERS.remove(token);
        }
    }

    public static Scope open(Consumer<Update> listener) {
        return new Scope(listener);
    }

    /** Le jeton d'un contexte d'outil, ou {@code null}. */
    public static String token(Map<String, Object> context) {
        return context != null && context.get(CONTEXT_KEY) instanceof String token ? token : null;
    }

    /** Une notification reçue ; un jeton inconnu, ou celui d'un appel terminé, est ignoré. */
    public static void publish(Object token, Double progress, Double total, String message) {
        Consumer<Update> listener = token == null ? null : LISTENERS.get(token.toString());
        if (listener == null || progress == null || !Double.isFinite(progress)) return;
        listener.accept(new Update(progress, total != null && Double.isFinite(total) && total > 0 ? total : null, message));
    }
}
