// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Où ouvrir les livrables d'un audit MyArchitec : la route {@code /reports/} que son serveur MCP
 * publie avec {@code --serve-reports}, et le dossier qu'elle expose.
 *
 * <p>Deux manières, la première l'emportant :
 * <ul>
 *   <li><b>relais</b> ({@code upstream-url}) — le navigateur ouvre une route de Kex, qui lit le fichier
 *       chez MyArchitec en présentant son jeton. C'est la seule possible quand {@code /reports/} est
 *       protégée : un onglet ouvert d'un lien n'emporte aucun en-tête ;</li>
 *   <li><b>direct</b> ({@code base-url}) — le navigateur joint MyArchitec lui-même, ce qui ne marche que
 *       sans jeton.</li>
 * </ul>
 * Sans l'une ni l'autre, la vue nomme le fichier sans lien : un lien deviné serait une impasse.
 *
 * @param baseUrl       l'adresse de {@code /reports/} telle que le navigateur la joint (mode direct)
 * @param outputRoot    le dossier que {@code --serve-reports} expose ; un chemin hors de lui n'a pas de lien
 * @param upstreamUrl   l'adresse de {@code /reports/} telle que Kex la joint (mode relais)
 * @param upstreamToken le jeton de MyArchitec, présenté par Kex et jamais transmis au navigateur
 * @param linkTtl       durée de validité d'un lien relayé
 * @param signingKey    clé de signature des liens ; vide, une clé aléatoire par processus
 * @param maxBytes      taille au-delà de laquelle un fichier n'est pas relayé
 * @param timeout       délai d'une lecture chez MyArchitec
 */
@ConfigurationProperties("kex.ui.a2ui.audit-reports")
public record AuditReportProperties(
        @DefaultValue("") String baseUrl,
        @DefaultValue("/audit-output") String outputRoot,
        @DefaultValue("") String upstreamUrl,
        @DefaultValue("") String upstreamToken,
        @DefaultValue("1h") Duration linkTtl,
        @DefaultValue("") String signingKey,
        @DefaultValue("50MB") DataSize maxBytes,
        @DefaultValue("30s") Duration timeout) {

    @ConstructorBinding
    public AuditReportProperties {
        baseUrl = baseUrl == null ? "" : baseUrl.strip();
        outputRoot = outputRoot == null || outputRoot.isBlank() ? "/audit-output" : outputRoot.strip();
        upstreamUrl = upstreamUrl == null ? "" : upstreamUrl.strip();
        upstreamToken = upstreamToken == null ? "" : upstreamToken.strip();
        linkTtl = linkTtl == null || linkTtl.isNegative() || linkTtl.isZero() ? Duration.ofHours(1) : linkTtl;
        signingKey = signingKey == null ? "" : signingKey;
        maxBytes = maxBytes == null || maxBytes.toBytes() <= 0 ? DataSize.ofMegabytes(50) : maxBytes;
        timeout = timeout == null || timeout.isNegative() || timeout.isZero() ? Duration.ofSeconds(30) : timeout;
    }

    /** Mode direct seul, pour les tests et les installations sans jeton. */
    public AuditReportProperties(String baseUrl, String outputRoot) {
        this(baseUrl, outputRoot, "", "", null, "", null, null);
    }
}
