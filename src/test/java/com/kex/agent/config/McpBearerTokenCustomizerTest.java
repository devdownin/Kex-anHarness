// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.Optional;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import static org.assertj.core.api.Assertions.assertThat;

class McpBearerTokenCustomizerTest {

    private static final List<McpAuthProperties.BearerToken> TOKENS = List.of(
            new McpAuthProperties.BearerToken("http://localhost:8080", "secret", null),
            new McpAuthProperties.BearerToken("https://vide.example.com", "  ", null));

    @Test
    void se_tait_sur_un_prefixe_sans_jeton_declare() {
        // La forme même d'un serveur MCP par défaut qui ne demande aucune authentification
        // (voir application.yml pour Kafka Explorer) : pas un avertissement à chaque démarrage.
        assertThat(collectLogs(TOKENS)).isEmpty();
    }

    @Test
    void avertit_sur_un_jeton_declare_sans_prefixe() {
        // Là, jamais posé nulle part : customize() ne l'applique qu'à une URL qui commence par
        // le préfixe, donc un jeton sans préfixe ne s'appliquera jamais à aucune requête.
        List<McpAuthProperties.BearerToken> tokens = List.of(
                new McpAuthProperties.BearerToken("  ", "orphelin", null));

        assertThat(collectLogs(tokens)).anySatisfy(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).contains("url-prefix");
        });
    }

    private static List<ILoggingEvent> collectLogs(List<McpAuthProperties.BearerToken> tokens) {
        Logger logger = (Logger) LoggerFactory.getLogger(McpBearerTokenCustomizer.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            new McpBearerTokenCustomizer(tokens);
        }
        finally {
            logger.detachAppender(logs);
        }
        return logs.list;
    }

    @Test
    void ajoute_le_jeton_sur_le_serveur_declare() {
        assertThat(authorizationFor("http://localhost:8080/mcp")).contains("Bearer secret");
    }

    @Test
    void ne_diffuse_pas_le_jeton_vers_un_autre_serveur() {
        assertThat(authorizationFor("https://autre.example.com/mcp")).isEmpty();
    }

    @Test
    void ne_diffuse_pas_le_jeton_vers_un_hote_qui_commence_par_le_meme_texte() {
        List<McpAuthProperties.BearerToken> tokens = List.of(
                new McpAuthProperties.BearerToken("https://mcp.example.com", "secret", null));

        assertThat(authorizationFor("https://mcp.example.com.attacker.test/mcp", tokens)).isEmpty();
    }

    @Test
    void respecte_la_frontiere_du_chemin_et_les_ports_par_defaut() {
        List<McpAuthProperties.BearerToken> tokens = List.of(
                new McpAuthProperties.BearerToken("https://mcp.example.com/api", "chemin", null));

        assertThat(authorizationFor("https://mcp.example.com:443/api/tools", tokens))
                .contains("Bearer chemin");
        assertThat(authorizationFor("https://mcp.example.com/apiv2", tokens)).isEmpty();
    }

    @Test
    void retient_le_prefixe_de_chemin_le_plus_specifique() {
        List<McpAuthProperties.BearerToken> tokens = List.of(
                new McpAuthProperties.BearerToken("https://mcp.example.com", "racine", null),
                new McpAuthProperties.BearerToken("https://mcp.example.com/admin", "admin", null));

        assertThat(authorizationFor("https://mcp.example.com/admin/tools", tokens))
                .contains("Bearer admin");
    }

    @Test
    void pose_le_jeton_tel_quel_dans_l_en_tete_declare() {
        // SpectraLLM lit X-API-Key et ignore Authorization : un porteur y répondrait 401.
        List<McpAuthProperties.BearerToken> tokens = List.of(
                new McpAuthProperties.BearerToken("http://spectra:8080", "cle", "X-API-Key"));
        String url = "http://spectra:8080/mcp";
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url));

        new McpBearerTokenCustomizer(tokens).customize(builder, "POST", URI.create(url), null, null);

        HttpRequest request = builder.build();
        assertThat(request.headers().firstValue("X-API-Key")).contains("cle");
        assertThat(request.headers().firstValue("Authorization")).isEmpty();
    }

    @Test
    void ignore_une_entree_sans_jeton() {
        assertThat(authorizationFor("https://vide.example.com/mcp")).isEmpty();
    }

    @Test
    void fusionne_les_entrees_nommees_sans_ecraser_les_autres_surcouches() {
        McpAuthProperties properties = new McpAuthProperties(
                List.of(new McpAuthProperties.BearerToken("http://explorer:8080", "ancien", null)),
                java.util.Map.of(
                        "explorer", new McpAuthProperties.BearerToken("http://explorer:8080", "oidc-token", null),
                        "spectrallm", new McpAuthProperties.BearerToken("http://spectra-api:8080", "cle-rag", "X-API-Key")));

        McpBearerTokenCustomizer customizer = new McpBearerTokenCustomizer(properties.effectiveTokens());

        assertThat(customizer.headerFor(URI.create("http://explorer:8080/mcp")))
                .contains(java.util.Map.entry("Authorization", "Bearer oidc-token"));
        assertThat(customizer.headerFor(URI.create("http://spectra-api:8080/mcp")))
                .contains(java.util.Map.entry("X-API-Key", "cle-rag"));
    }

    private static Optional<String> authorizationFor(String url) {
        return authorizationFor(url, TOKENS);
    }

    private static Optional<String> authorizationFor(String url, List<McpAuthProperties.BearerToken> tokens) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url));
        new McpBearerTokenCustomizer(tokens).customize(builder, "POST", URI.create(url), null, null);
        return builder.build().headers().firstValue("Authorization");
    }
}
