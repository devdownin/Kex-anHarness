// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ContentSecurityPolicyHeaderWriter;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.util.StringUtils;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    /**
     * La console ne charge que ses propres fichiers : ni script en ligne, ni origine tierce. Le jeton
     * vit dans l'onglet ; si un contenu injecté passait un jour, il ne pourrait ni s'exécuter ni sortir.
     */
    static final String CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; "
            + "frame-ancestors 'none'";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, AgentProperties properties,
                                            RateLimitProperties rateLimit, OidcProperties oidc,
                                            ObjectProvider<JwtDecoder> jwtDecoder,
                                            ObjectProvider<RateLimiter> rateLimiter) throws Exception {
        Map<String, ApiKeyAuthFilter.Credential> credentialsByName = credentialsByName(properties);
        if (credentialsByName.isEmpty()) {
            log.warn("kex.agent.api-key est vide : /api/** répondra 503. Définir KEX_AGENT_API_KEY.");
        }
        http
                // CSRF levé uniquement sur /api/**, pas globalement : ces routes n'acceptent qu'un
                // bearer explicite, qu'un navigateur n'attache jamais de lui-même en cross-site —
                // il n'y a donc aucun credential ambiant à détourner. Partout ailleurs la
                // protection reste active, pour qu'une future route servie à un navigateur ne
                // l'hérite pas désactivée.
                .csrf(csrf -> csrf.ignoringRequestMatchers("/api/**"))
                // Swagger UI pose ses styles en ligne et n'a pas de jeton à protéger : il reste hors de la
                // politique. Une réponse qui porte déjà la sienne (relais des rapports) la garde.
                .headers(headers -> headers.addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(
                        new NegatedRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher("/swagger-ui/**")),
                        new ContentSecurityPolicyHeaderWriter(CONTENT_SECURITY_POLICY))))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        // Sondes de conteneur : ouvertes, elles ne divulguent rien d'exploitable.
                        // /actuator/prometheus, lui, reste authentifié : il porte le modèle,
                        // le volume de jetons et les outils appelés.
                        .requestMatchers(EndpointRequest.to("health")).permitAll()
                        // La *forme* de l'API est déjà publique : elle est dans le README et dans
                        // ce dépôt. Authentifier la spécification cacherait ce que personne ne
                        // cherche et rendrait Swagger UI inutilisable dans un navigateur. Ce qui
                        // est protégé, ce sont les routes qui agissent et qui coûtent.
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html")
                        .permitAll()
                        // La console est du HTML, du CSS et du JavaScript inertes : elle n'agit
                        // pas et ne porte aucun secret — le jeton est saisi dans le navigateur et
                        // n'existe que côté client. Même posture que Swagger UI ci-dessus, et même
                        // raison : l'authentifier la rendrait inutilisable sans rien protéger. Les
                        // chemins sont énumérés plutôt que laissés à un joker de racine, pour
                        // qu'une future route servie ici n'hérite pas de l'ouverture.
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/app", "/app/",
                                "/app/index.html", "/assets/**").permitAll()
                        // La carte A2A se lit avant de savoir s'authentifier : c'est elle qui dit
                        // comment (securitySchemes). Elle n'existe que si kex.a2a.server.enabled, ne
                        // porte que le nom, la description et les compétences publiés, et le
                        // chemin est exact, GET seulement. JSON-RPC, lui, reste authentifié.
                        .requestMatchers(HttpMethod.GET, "/.well-known/agent-card.json").permitAll()
                        // Le rappel de messagerie ne porte pas de bearer : Slack ou Teams n'en
                        // émettent pas. Ni l'une ni l'autre route n'est ouverte pour autant — l'une
                        // n'existe que si kex.agent.channels.inbound.enabled, l'autre que si
                        // channels.slack-signing-secret est renseignée ; chacune exige sa propre
                        // signature HMAC sur le corps brut avec fenêtre d'horodatage, et n'agit que
                        // pour un expéditeur déclaré. Énumérées au chemin exact, jamais par un
                        // joker sur /api/agent/channels.
                        .requestMatchers(HttpMethod.POST, "/api/agent/channels/callback",
                                "/api/agent/channels/slack/interactivity").permitAll()
                        // Les livrables MyArchitec s'ouvrent dans un nouvel onglet, qui ne porte pas de
                        // bearer. L'autorisation est le ticket HMAC du chemin, à échéance et borné à un
                        // dossier, vérifié par AuditReportRelay avant toute lecture ; GET seul, sous ce
                        // préfixe seul, et la route n'existe que si kex.ui.a2ui.enabled.
                        .requestMatchers(HttpMethod.GET, "/api/agent/ui/audit-reports/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/agent/chat", "/api/agent/chat/structured",
                                "/api/agent/chat/stream", "/api/agent/chat/suggestions", "/api/agent/chat/suggestions/used",
                                "/api/agent/chat/feedback", "/api/agent/chat/second-opinion",
                                "/api/agent/conversations/*/branch",
                                "/api/agent/kafka/sql/assist").hasAnyRole("CHAT", "OPERATOR", "ADMIN")
                        // Les boutons des vues A2UI : la vue est montrée au chat, et l'action ne relance qu'un
                        // outil en lecture seule, pour l'espace qui l'a reçue (A2uiActions).
                        .requestMatchers(HttpMethod.POST, "/api/agent/ui/actions").hasAnyRole("CHAT", "OPERATOR", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/agent/workspace/requests", "/api/agent/workspace/requests/*",
                                "/api/agent/workspace/missions", "/api/agent/workspace/missions/catalog")
                                .hasAnyRole("CHAT", "OPERATOR", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/agent/workspace/requests/stream", "/api/agent/workspace/requests/*/recover/stream",
                                "/api/agent/workspace/missions", "/api/agent/workspace/missions/*/attach",
                                "/api/agent/workspace/missions/*/verify")
                                .hasAnyRole("CHAT", "OPERATOR", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/agent/workspace/requests/*/plan")
                                .hasAnyRole("OPERATOR", "ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/agent/conversations/**")
                                .hasAnyRole("CHAT", "OPERATOR", "ADMIN")
                        // Lecture pure, sans effet, ouverte à qui peut déjà converser : savoir à
                        // quel locataire on écrit n'est pas un privilège de plus.
                        .requestMatchers(HttpMethod.GET, "/api/agent/whoami", "/api/agent/skills/available")
                                .hasAnyRole("CHAT", "OPERATOR", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/agent/a2a/v1", "/api/agent/a2a/v1/stream")
                                .hasAnyRole("CHAT", "OPERATOR", "ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/agent/supervision/cycles",
                                "/api/agent/supervision/processes/*/maintenance",
                                "/api/agent/supervision/alerts/episodes/*/take",
                                "/api/agent/supervision/alerts/episodes/*/handover",
                                "/api/agent/supervision/alerts/episodes/*/notes",
                                "/api/agent/supervision/decisions/*/approve",
                                "/api/agent/supervision/decisions/*/reject",
                                "/api/agent/supervision/pause", "/api/agent/supervision/resume",
                                "/api/agent/supervision/notify/test").hasAnyRole("OPERATOR", "ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/agent/supervision/processes/*/maintenance")
                                .hasAnyRole("OPERATOR", "ADMIN")
                        // Retirer une compétence approuvée change le prompt système de toutes les
                        // conversations suivantes du même propriétaire — même pouvoir que l'approuver.
                        .requestMatchers(HttpMethod.POST, "/api/agent/mcp/servers/*/tools/*",
                                "/api/agent/knowledge", "/api/agent/skills/*/approve",
                                "/api/agent/skills/*/reject", "/api/agent/skills/*/probe", "/api/agent/skills/probe-together",
                                "/api/agent/skills/*/retire", "/api/agent/skills/import/*",
                                "/api/agent/skills/consolidation/draft-runbook",
                                "/api/agent/rag-feedback/export",
                                "/api/agent/memory/summaries/*/contradict").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/agent/mcp/servers",
                                "/api/agent/supervision/processes",
                                "/api/agent/supervision/qualifications/*/*/requalify",
                                "/api/agent/mcp/servers/test", "/api/agent/mcp/servers/*/enabled",
                                "/api/agent/mcp/servers/*/refresh", "/api/agent/mcp/configuration",
                                "/api/agent/mcp/catalog/*/install", "/api/agent/mcp/catalog/discover/*/*/install",
                                "/api/agent/a2a/agents", "/api/agent/a2a/agents/discover",
                                "/api/agent/a2a/agents/*/refresh",
                                "/api/agent/a2a/agents/*/approve", "/api/agent/a2a/agents/*/revoke")
                                .hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/agent/mcp/servers/*").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PATCH, "/api/agent/mcp/servers/*/secret").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/agent/mcp/servers/*",
                                "/api/agent/a2a/agents/*").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/agent/supervision/policy",
                                "/api/agent/charter", "/api/agent/forecasts/processes/*/associations").hasRole("ADMIN")
                        // Transverse par construction — voir SkillsController.reviewQueue — donc
                        // au même niveau d'accès que trancher elle-même, pas celui d'une lecture
                        // ordinaire de compétences.
                        .requestMatchers(HttpMethod.GET, "/api/agent/skills/review-queue",
                                "/api/agent/skills/consolidation",
                                "/api/agent/rag-feedback/status",
                                "/api/agent/skills/*/probe-suggestion", "/api/agent/skills/*/precedents",
                                "/api/agent/skills/*/promotion-check").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/agent/memory/*",
                                "/api/agent/memory/summaries/*", "/api/agent/knowledge")
                                .hasRole("ADMIN")
                        // Le dépôt d'alertes n'existe que si kex.agent.investigation.ingestion.enabled ; la
                        // règle est posée sans condition, pour qu'un rôle ALERTS n'atteigne rien d'autre.
                        .requestMatchers(HttpMethod.POST, "/api/agent/investigations/alerts")
                                .hasAnyRole("ALERTS", "OPERATOR", "ADMIN")
                        // AMIS — réception webhook authentifiée par secret propre à l'endpoint (double clé
                        // Bearer/Basic ou HMAC pour WEBHOOK_GENERIC) avec réponse uniforme 401 anti-énumération.
                        // Chemin exact à un segment ; la route n'existe que si kex.agent.amis.enabled=true.
                        .requestMatchers(HttpMethod.POST, "/api/v1/ingestion/webhooks/*").permitAll()
                        // AMIS — lecture brute strictement réservée au rôle dédié RAW_PAYLOAD_READER.
                        .requestMatchers(HttpMethod.GET, "/api/v1/ingestion/notifications/*/payload")
                                .hasRole("RAW_PAYLOAD_READER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/ingestion/notifications",
                                "/api/v1/ingestion/notifications/*", "/api/v1/ingestion/rejections")
                                .hasAnyRole("MONITORING_VIEWER", "MONITORING_OPERATOR", "MONITORING_ADMIN", "ADMIN")
                        // AMIS — gestion des sources et rotation de secrets.
                        .requestMatchers(HttpMethod.POST, "/api/v1/monitoring/sources",
                                "/api/v1/monitoring/sources/*/rotate-secret")
                                .hasAnyRole("MONITORING_ADMIN", "ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/monitoring/sources/*")
                                .hasAnyRole("MONITORING_ADMIN", "ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/monitoring/sources/*")
                                .hasAnyRole("MONITORING_ADMIN", "ADMIN")
                        // AMIS — opérations (test, query, réconciliation, quarantaine, replay).
                        .requestMatchers(HttpMethod.POST, "/api/v1/monitoring/sources/*/test",
                                "/api/v1/monitoring/sources/*/query", "/api/v1/monitoring/sources/*/reconcile",
                                "/api/v1/monitoring/parsers/test", "/api/v1/monitoring/quarantine/*/dismiss",
                                "/api/v1/monitoring/replay-jobs", "/api/v1/monitoring/replay-jobs/*/cancel")
                                .hasAnyRole("MONITORING_OPERATOR", "MONITORING_ADMIN", "ADMIN")
                        // AMIS — création et promotion de parseurs strictement réservées à PARSER_ADMIN.
                        .requestMatchers(HttpMethod.POST, "/api/v1/monitoring/parsers",
                                "/api/v1/monitoring/parsers/*/transition",
                                "/api/v1/monitoring/formats/unknown/*/propose-mapping")
                                .hasRole("PARSER_ADMIN")
                        // AMIS — façade ENF multi-Prometheus.
                        .requestMatchers(HttpMethod.POST, "/api/v1/monitoring/requirements/evaluate")
                                .hasAnyRole("MONITORING_SERVICE", "ADMIN")
                        // AMIS — audit chaîné.
                        .requestMatchers(HttpMethod.GET, "/api/v1/monitoring/audit",
                                "/api/v1/monitoring/audit/integrity")
                                .hasAnyRole("AUDITOR", "ADMIN")
                        // AMIS — consultations lecture seule.
                        .requestMatchers(HttpMethod.GET, "/api/v1/monitoring/**")
                                .hasAnyRole("MONITORING_VIEWER", "MONITORING_OPERATOR", "MONITORING_ADMIN",
                                        "MONITORING_SERVICE", "ADMIN")
                        .requestMatchers("/api/agent/tasks/**", "/api/agent/tasks").hasAnyRole("OPERATOR", "ADMIN")
                        .requestMatchers("/api/agent/**").hasAnyRole("OPERATOR", "ADMIN")
                        .requestMatchers(EndpointRequest.to("prometheus")).hasAnyRole("METRICS", "ADMIN")
                        .requestMatchers(EndpointRequest.toAnyEndpoint()).hasRole("ADMIN")
                        .anyRequest().authenticated())
                .addFilterBefore(new ApiKeyAuthFilter(credentialsByName),
                        UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(new ApiKeyAuthenticationEntryPoint(!credentialsByName.isEmpty())));

        // Présent seulement si un émetteur est configuré : sans lui, l'autoconfiguration de Spring
        // Boot ne déclare aucun JwtDecoder et la chaîne reste exactement celle d'avant. Avec lui,
        // les clés API continuent de fonctionner — c'est tout l'objet du résolveur ci-dessous.
        if (jwtDecoder.getIfAvailable() != null) {
            List<byte[]> apiKeys = credentialsByName.values().stream()
                    .map(ApiKeyAuthFilter.Credential::token)
                    .toList();
            http.oauth2ResourceServer(oauth2 -> oauth2
                    .bearerTokenResolver(new ApiKeyAwareBearerTokenResolver(apiKeys))
                    .jwt(jwt -> jwt.jwtAuthenticationConverter(new JwtActorConverter(oidc))));
            log.info("Authentification OIDC active : l'audit nommera une personne, claim {}",
                    oidc.usernameClaim());
        }

        if (rateLimit.enabled()) {
            // Après l'autorisation : un appel non authentifié doit être refusé, pas consommer
            // le quota des appelants légitimes.
            http.addFilterAfter(new RateLimitFilter(rateLimiter.getObject()), AuthorizationFilter.class);
        }
        return http.build();
    }

    /**
     * {@code apiKey} reste le jeton anonyme historique ({@code kex-agent-api}) ; {@code apiKeys}
     * ajoute des jetons nommés qui deviennent chacun un principal distinct. Un ordre stable évite
     * qu'un doublon de nom entre les deux sources dépende de l'ordre d'itération d'une Map.
     */
    private static Map<String, ApiKeyAuthFilter.Credential> credentialsByName(AgentProperties properties) {
        Map<String, ApiKeyAuthFilter.Credential> credentials = new LinkedHashMap<>();
        if (StringUtils.hasText(properties.apiKey())) {
            credentials.put("kex-agent-api", credential(properties.apiKey(), ApiRole.ADMIN, "kex-agent-api"));
        }
        properties.apiKeys().forEach((name, token) -> {
            if (StringUtils.hasText(token)) {
                credentials.put(name, credential(token, properties.apiKeyRoles().getOrDefault(name, ApiRole.CHAT),
                        properties.apiKeyTenants().getOrDefault(name, name)));
            }
        });
        return credentials;
    }

    private static ApiKeyAuthFilter.Credential credential(String token, ApiRole role, String tenant) {
        return new ApiKeyAuthFilter.Credential(token.getBytes(StandardCharsets.UTF_8), Set.of(role), tenant);
    }
}
