// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.modern.client.McpTimeoutException;
import io.modelcontextprotocol.modern.client.transport.McpHttpStatusException;

/**
 * Pourquoi une connexion MCP ne sert pas ses outils en ce moment.
 *
 * <p>Le message du SDK (« Client failed to initialize by explicit API call ») dit la même chose d'un
 * jeton refusé et d'un serveur éteint. La cause est donc lue dans la chaîne d'exceptions et rendue
 * dans un vocabulaire fermé : le texte brut peut citer une adresse ou un en-tête, et celui-ci part
 * vers le modèle et la console.
 *
 * @param since premier échec de la panne en cours, inchangé tant que la connexion n'est pas revenue
 */
public record McpOutage(String connection, Cause cause, String message, Instant since) {

    public enum Cause {
        UNAUTHORIZED("accès refusé : le jeton est absent, erroné ou sans droit suffisant"),
        NOT_FOUND("aucun service MCP à cette adresse : le chemin est à vérifier"),
        UNREACHABLE("adresse injoignable : le serveur est arrêté, ou son URL est erronée"),
        NO_RESPONSE("le serveur ne répond pas dans le délai prévu"),
        SUSPENDED("appels suspendus après plusieurs échecs de suite"),
        FAILED("la connexion a échoué ; le détail est dans les journaux de l'agent");

        private static final Pattern STATUS = Pattern.compile("(?i)status code:\\s*(\\d{3})\\b");

        private final String label;

        Cause(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public static Cause of(Throwable failure) {
            Set<Throwable> seen = new HashSet<>();
            for (Throwable at = failure; at != null && seen.add(at); at = at.getCause()) {
                Cause cause = direct(at);
                if (cause != FAILED) return cause;
            }
            return FAILED;
        }

        private static Cause direct(Throwable failure) {
            return switch (failure) {
                case McpHttpClientTransportAuthorizationException ignored -> UNAUTHORIZED;
                case McpHttpStatusException http -> ofStatus(http.statusCode());
                // Avant ConnectException : HttpConnectTimeoutException est un délai, pas un refus.
                case HttpTimeoutException ignored -> NO_RESPONSE;
                case TimeoutException ignored -> NO_RESPONSE;
                case McpTimeoutException ignored -> NO_RESPONSE;
                case ConnectException ignored -> UNREACHABLE;
                case UnknownHostException ignored -> UNREACHABLE;
                case UnresolvedAddressException ignored -> UNREACHABLE;
                default -> statusInMessage(failure.getMessage());
            };
        }

        /** Le client 2025 ne porte un statut autre que 401 et 403 que dans son message. */
        private static Cause statusInMessage(String message) {
            Matcher status = message == null ? null : STATUS.matcher(message);
            return status != null && status.find() ? ofStatus(Integer.parseInt(status.group(1))) : FAILED;
        }

        private static Cause ofStatus(int status) {
            return switch (status) {
                case 401, 403 -> UNAUTHORIZED;
                case 404, 405 -> NOT_FOUND;
                default -> FAILED;
            };
        }
    }

    static McpOutage of(String connection, Cause cause, Instant since) {
        return new McpOutage(connection, cause, cause.label(), since);
    }
}
