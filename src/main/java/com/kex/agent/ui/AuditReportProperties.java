// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Où ouvrir les livrables d'un audit MyArchitec : la route {@code /reports/} que son serveur MCP
 * publie avec {@code --serve-reports}, et le dossier qu'elle expose.
 *
 * <p>Les outils de MyArchitec rendent des chemins de <em>son</em> système de fichiers
 * ({@code /audit-output/audit-dashboard.html}). Sans adresse configurée, la vue nomme le fichier sans
 * lien : un lien deviné vers un hôte que le navigateur ne joint pas serait une impasse.
 *
 * @param baseUrl    l'adresse de {@code /reports/} telle que le navigateur la joint, vide pour aucun lien
 * @param outputRoot le dossier que {@code --serve-reports} expose ; un chemin hors de lui n'a pas de lien
 */
@ConfigurationProperties("kex.ui.a2ui.audit-reports")
public record AuditReportProperties(
        @DefaultValue("") String baseUrl,
        @DefaultValue("/audit-output") String outputRoot) {

    public AuditReportProperties {
        baseUrl = baseUrl == null ? "" : baseUrl.strip();
        outputRoot = outputRoot == null || outputRoot.isBlank() ? "/audit-output" : outputRoot.strip();
    }
}
