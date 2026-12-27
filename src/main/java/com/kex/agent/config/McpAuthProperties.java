// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Jetons à injecter sur les transports MCP HTTP, par préfixe d'URL.
 *
 * <p>Les entrées nommées ({@code kex.mcp.tokens.<nom>.*}) fusionnent naturellement entre surcouches
 * Docker Compose (ex. {@code compose.identity.yml} + {@code compose.rag.yml}), contrairement à la
 * liste positionnelle historique {@code kex.mcp.bearer-tokens[]} qu'une surcouche remplace en bloc.
 */
@ConfigurationProperties("kex.mcp")
public record McpAuthProperties(@DefaultValue List<BearerToken> bearerTokens,
                                Map<String, BearerToken> tokens) {

    @ConstructorBinding
    public McpAuthProperties {
        bearerTokens = bearerTokens == null ? List.of() : List.copyOf(bearerTokens);
        tokens = tokens == null ? Map.of() : Map.copyOf(tokens);
    }

    public McpAuthProperties(List<BearerToken> bearerTokens) {
        this(bearerTokens, Map.of());
    }

    /** Entrées nommées en priorité (gagnent sur même préfixe), suivies de la liste historique. */
    public List<BearerToken> effectiveTokens() {
        List<BearerToken> merged = new ArrayList<>(tokens.size() + bearerTokens.size());
        merged.addAll(tokens.values());
        merged.addAll(bearerTokens);
        return List.copyOf(merged);
    }

    /**
     * @param header en-tête qui porte le jeton tel quel ; absent, {@code Authorization: Bearer}.
     *               Tous les serveurs n'attendent pas un porteur : SpectraLLM lit {@code X-API-Key}
     *               et répond 401 à un {@code Authorization} qu'il ne regarde pas.
     */
    public record BearerToken(String urlPrefix, String token, String header,
                              ClientCredentials clientCredentials) {

        /** Binding Spring sur le constructeur canonique : sans cela, deux constructeurs le rendent ambigu. */
        @ConstructorBinding
        public BearerToken {
        }

        public BearerToken(String urlPrefix, String token, String header) {
            this(urlPrefix, token, header, null);
        }
    }

    /**
     * Jeton obtenu par le flux OAuth2 {@code client_credentials} et renouvelé avant son expiration,
     * pour les serveurs dont le jeton est de courte durée (Autoroutes : 5 minutes sous Keycloak).
     * Posé, il remplace {@code token}, qui reste le cas du secret statique.
     *
     * @param tokenUri endpoint de jeton du fournisseur d'identité
     * @param scope    facultatif, séparé par des espaces
     */
    public record ClientCredentials(String tokenUri, String clientId, String clientSecret, String scope) {
    }
}
