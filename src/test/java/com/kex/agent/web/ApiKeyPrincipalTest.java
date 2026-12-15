// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.web;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Avec des clés API nommées, l'acteur inscrit à l'audit est le nom de l'opérateur, pas un jeton
 * unique et anonyme partagé par tout le monde.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"kex.agent.api-keys.ops-console=jeton-ops", "kex.agent.api-keys.ci-pipeline=jeton-ci",
                "kex.agent.api-keys.chat-client=jeton-chat", "kex.agent.api-keys.admin=jeton-admin",
                "kex.agent.api-key-roles.ops-console=OPERATOR", "kex.agent.api-key-roles.ci-pipeline=OPERATOR",
                "kex.agent.api-key-roles.admin=ADMIN",
                "kex.agent.api-keys.scraper=jeton-metriques", "kex.agent.api-key-roles.scraper=METRICS",
                "kex.agent.api-keys.alertmanager=jeton-alertes", "kex.agent.api-key-roles.alertmanager=ALERTS",
                "kex.agent.rate-limit.enabled=false"})
@ActiveProfiles("test")
class ApiKeyPrincipalTest {

    @LocalServerPort
    int port;

    @Test
    void distingue_deux_operateurs_nommes_dans_l_audit() throws Exception {
        post("/api/agent/supervision/pause", "Bearer jeton-ops");
        post("/api/agent/supervision/resume", "Bearer jeton-ci");

        String audit = get("/api/agent/supervision/audit", "Bearer jeton-ops");

        assertThat(audit).contains("\"actor\":\"ops-console\"").contains("\"actor\":\"ci-pipeline\"");
    }

    @Test
    void refuse_toujours_un_jeton_qui_ne_correspond_a_aucun_nom() throws Exception {
        assertThat(status("/api/agent/mcp/servers", "Bearer inconnu")).isEqualTo(401);
    }

    @Test
    void une_clef_de_chat_ne_peut_pas_piloter_la_supervision() throws Exception {
        assertThat(postStatus("/api/agent/supervision/pause", "Bearer jeton-chat")).isEqualTo(403);
    }

    @Test
    void le_chat_lit_uniquement_le_catalogue_utilisable() throws Exception {
        assertThat(status("/api/agent/skills/available", "Bearer jeton-chat")).isEqualTo(200);
        assertThat(status("/api/agent/skills", "Bearer jeton-chat")).isEqualTo(403);
        assertThat(status("/api/agent/skills/review-queue", "Bearer jeton-chat")).isEqualTo(403);
    }

    @Test
    void un_operateur_ne_peut_pas_invoquer_directement_un_outil_mcp() throws Exception {
        assertThat(postStatus("/api/agent/mcp/servers/inconnu/tools/x", "Bearer jeton-ops")).isEqualTo(403);
        assertThat(postStatus("/api/agent/mcp/servers/inconnu/tools/x", "Bearer jeton-admin")).isEqualTo(404);
    }

    @Test
    void seul_un_admin_peut_tester_ou_modifier_une_connexion_mcp() throws Exception {
        assertThat(postStatus("/api/agent/mcp/servers/test", "Bearer jeton-ops")).isEqualTo(403);
        // Le 400 vient du corps absent : il prouve que la sécurité a bien laissé passer l'admin.
        assertThat(postStatus("/api/agent/mcp/servers/test", "Bearer jeton-admin")).isEqualTo(400);
        assertThat(postStatus("/api/agent/mcp/configuration", "Bearer jeton-ops")).isEqualTo(403);
    }

    @Test
    void seul_un_admin_peut_installer_depuis_la_decouverte_mcp() throws Exception {
        assertThat(postStatus("/api/agent/mcp/catalog/discover/docker/fetch/install", "Bearer jeton-ops"))
                .isEqualTo(403);
        // Le 400 vient du corps absent : il prouve que la sécurité a bien laissé passer l'admin.
        assertThat(postStatus("/api/agent/mcp/catalog/discover/docker/fetch/install", "Bearer jeton-admin"))
                .isEqualTo(400);
    }

    /**
     * Même geste que la découverte, mais au niveau de la chaîne de filtres cette fois : le
     * contrôleur vérifie déjà ADMIN lui-même (McpCatalogController.install), la ligne dédiée dans
     * SecurityConfig n'a jusqu'ici jamais été prouvée par un test tournant sur le vrai contexte
     * Spring Security plutôt que sur le seul contrôleur.
     */
    @Test
    void seul_un_admin_peut_installer_depuis_le_catalogue_mcp_recommande() throws Exception {
        assertThat(postStatus("/api/agent/mcp/catalog/microsoft-learn/install", "Bearer jeton-ops"))
                .isEqualTo(403);
        // Le 400 vient du corps absent : il prouve que la sécurité a bien laissé passer l'admin.
        assertThat(postStatus("/api/agent/mcp/catalog/microsoft-learn/install", "Bearer jeton-admin"))
                .isEqualTo(400);
    }

    @Test
    void seul_un_admin_peut_approuver_une_competence() throws Exception {
        // Une compétence approuvée s'injecte durablement dans le prompt système de chaque
        // conversation future du même propriétaire — même pouvoir que POST /api/agent/knowledge,
        // qui exige déjà ADMIN.
        assertThat(postStatus("/api/agent/skills/inconnue/approve", "Bearer jeton-ops")).isEqualTo(403);
        // Le 409 vient de la compétence inconnue : il prouve que la sécurité a laissé passer l'admin.
        assertThat(postJsonStatus("/api/agent/skills/inconnue/approve", "Bearer jeton-admin", "{}"))
                .isEqualTo(409);
    }

    /** Le rejeu dépense du budget de modèle et appelle des outils au nom du propriétaire. */
    @Test
    void seul_un_admin_peut_rejouer_une_competence() throws Exception {
        assertThat(postJsonStatus("/api/agent/skills/inconnue/probe", "Bearer jeton-ops",
                "{\"request\":\"Le lag ?\"}")).isEqualTo(403);
        // 409 : rejeu désactivé ou compétence inconnue — la sécurité a laissé passer l'admin.
        assertThat(postJsonStatus("/api/agent/skills/inconnue/probe", "Bearer jeton-admin",
                "{\"request\":\"Le lag ?\"}")).isEqualTo(409);
    }

    /**
     * Même niveau d'accès que la revue qu'elle rend trouvable — pas celui d'une lecture ordinaire
     * de compétences, qu'{@code OPERATOR} a déjà.
     */
    @Test
    void seul_un_admin_peut_lister_la_file_de_revue() throws Exception {
        assertThat(status("/api/agent/skills/review-queue", "Bearer jeton-ops")).isEqualTo(403);
        assertThat(status("/api/agent/skills/review-queue", "Bearer jeton-admin")).isEqualTo(200);
    }

    @Test
    void seul_un_admin_peut_rejouer_des_competences_ensemble() throws Exception {
        assertThat(postStatus("/api/agent/skills/probe-together", "Bearer jeton-ops")).isEqualTo(403);
        // Le 400 vient du corps absent : la sécurité a laissé passer l'admin.
        assertThat(postStatus("/api/agent/skills/probe-together", "Bearer jeton-admin")).isEqualTo(400);
    }

    /** Un import remplit la file de revue de textes venus d'un serveur tiers : même pouvoir que trancher. */
    @Test
    void seul_un_admin_peut_importer_les_competences_d_un_serveur_mcp() throws Exception {
        assertThat(postStatus("/api/agent/skills/import/inconnu", "Bearer jeton-ops")).isEqualTo(403);
        // Le 404 vient du serveur inconnu : la sécurité a laissé passer l'admin.
        assertThat(postStatus("/api/agent/skills/import/inconnu", "Bearer jeton-admin")).isEqualTo(404);
    }

    /** La suggestion lit une compétence en attente de n'importe quel propriétaire, comme la file. */
    @Test
    void seul_un_admin_peut_lire_une_suggestion_de_rejeu() throws Exception {
        assertThat(status("/api/agent/skills/inconnue/probe-suggestion", "Bearer jeton-ops")).isEqualTo(403);
        // Le 409 vient de la compétence inconnue : la sécurité a laissé passer l'admin.
        assertThat(status("/api/agent/skills/inconnue/probe-suggestion", "Bearer jeton-admin")).isEqualTo(409);
    }

    /**
     * Rejeter engage autant qu'approuver depuis que la revue porte sur n'importe quel propriétaire :
     * sans cette règle, un opérateur pourrait vider la file de revue d'une autre équipe.
     */
    @Test
    void seul_un_admin_peut_rejeter_une_competence() throws Exception {
        assertThat(postStatus("/api/agent/skills/inconnue/reject", "Bearer jeton-ops")).isEqualTo(403);
        assertThat(postJsonStatus("/api/agent/skills/inconnue/reject", "Bearer jeton-admin", "{}"))
                .isEqualTo(409);
    }

    @Test
    void seul_un_admin_peut_supprimer_un_resume_durable() throws Exception {
        // Même exigence que DELETE /api/agent/memory/{id} pour un fait court : un résumé durable
        // n'est pas moins sensible.
        assertThat(deleteStatus("/api/agent/memory/summaries/inconnu", "Bearer jeton-ops")).isEqualTo(403);
        assertThat(deleteStatus("/api/agent/memory/summaries/inconnu", "Bearer jeton-admin")).isEqualTo(404);
    }

    /**
     * Preuve au niveau de la chaîne de filtres, pas du contrôleur : ce contexte n'active ni le
     * profil {@code shared-memory} ni {@code kex.agent.automation.enabled}, donc aucun bean
     * AutomationController n'existe ici. Le 403 vient donc bien du joker
     * {@code /api/agent/**}.hasAnyRole(OPERATOR, ADMIN) de SecurityConfig, avant même que
     * l'absence de contrôleur ne puisse se traduire en 404.
     */
    @Test
    void une_clef_de_chat_ne_peut_pas_piloter_les_automatisations() throws Exception {
        assertThat(status("/api/agent/automations", "Bearer jeton-chat")).isEqualTo(403);
    }

    /**
     * Contrairement aux automatisations, ChannelStatusController existe toujours ({@link
     * com.kex.agent.channels.ChannelProperties} vient d'un {@code @ConfigurationPropertiesScan}
     * global) : le 200 ci-dessous prouve un vrai succès, pas une absence de contrôleur masquée
     * par un 403 qui arriverait de toute façon.
     */
    @Test
    void une_clef_de_chat_ne_peut_pas_lire_les_canaux_de_notification() throws Exception {
        assertThat(status("/api/agent/channels/status", "Bearer jeton-chat")).isEqualTo(403);
        assertThat(status("/api/agent/channels/status", "Bearer jeton-ops")).isEqualTo(200);
    }

    private void post(String path, String authorization) throws IOException, InterruptedException {
        postStatus(path, authorization);
    }

    private int postStatus(String path, String authorization) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private int postJsonStatus(String path, String authorization, String json) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", authorization)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    private int deleteStatus(String path, String authorization) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", authorization)
                .DELETE()
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    @Test
    void only_admin_can_persist_forecast_associations_and_chat_cannot_read_them() throws Exception {
        String path = "/api/agent/forecasts/processes/unknown/associations";
        assertThat(status(path, "Bearer jeton-chat")).isEqualTo(403);
        for (String token : new String[] {"jeton-ops", "jeton-chat", "jeton-admin"}) {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString("{\"associations\":[]}")).build();
            try (HttpClient client = HttpClient.newHttpClient()) {
                assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode())
                        .isEqualTo(token.equals("jeton-admin") ? 404 : 403);
            }
        }
    }

    private String get(String path, String authorization) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", authorization)
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString()).body();
        }
    }

    /** Un collecteur lit les métriques sans pouvoir rien d'autre, ni piloter ni converser. */
    @Test
    void une_cle_metrics_lit_prometheus_et_rien_d_autre() throws IOException, InterruptedException {
        assertThat(status("/actuator/prometheus", "Bearer jeton-metriques")).isEqualTo(200);
        assertThat(status("/actuator/metrics", "Bearer jeton-metriques")).isEqualTo(403);
        assertThat(status("/api/agent/supervision/status", "Bearer jeton-metriques")).isEqualTo(403);
        assertThat(status("/api/agent/whoami", "Bearer jeton-metriques")).isEqualTo(403);
        // Une clé de conversation, elle, ne lit toujours pas les métriques.
        assertThat(status("/actuator/prometheus", "Bearer jeton-chat")).isEqualTo(403);
    }

    /**
     * Une clé d'Alertmanager dépose des alertes et rien d'autre. Le dépôt n'est pas allumé ici : 404
     * dit que la règle de sécurité a laissé passer, 403 qu'elle a refusé.
     */
    @Test
    void une_cle_alerts_depose_des_alertes_et_rien_d_autre() throws IOException, InterruptedException {
        assertThat(postJsonStatus("/api/agent/investigations/alerts", "Bearer jeton-alertes", "{\"alerts\":[]}"))
                .isEqualTo(404);
        assertThat(postJsonStatus("/api/agent/investigations", "Bearer jeton-alertes", "{}")).isEqualTo(403);
        assertThat(status("/api/agent/investigations", "Bearer jeton-alertes")).isEqualTo(403);
        assertThat(status("/api/agent/whoami", "Bearer jeton-alertes")).isEqualTo(403);
        assertThat(status("/actuator/prometheus", "Bearer jeton-alertes")).isEqualTo(403);
        // Une clé de conversation ne dépose pas d'alertes.
        assertThat(postJsonStatus("/api/agent/investigations/alerts", "Bearer jeton-chat", "{\"alerts\":[]}"))
                .isEqualTo(403);
    }

    private int status(String path, String authorization) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", authorization)
                .build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }
}
