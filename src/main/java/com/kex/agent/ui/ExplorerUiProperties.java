// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.net.URI;
import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * L'adresse d'Argos Explorer telle que le navigateur la joint. Ce n'est pas celle du serveur MCP :
 * dans un déploiement en conteneurs, l'agent joint {@code http://explorer:8080}, que personne ne peut
 * ouvrir depuis son poste. Vide, les vues n'ont pas de lien plutôt qu'un lien deviné.
 */
@ConfigurationProperties("kex.ui.a2ui.explorer")
public record ExplorerUiProperties(@DefaultValue("") String baseUrl) {

    public ExplorerUiProperties {
        baseUrl = httpBase(baseUrl);
    }

    private static String httpBase(String configured) {
        if (configured == null || configured.isBlank()) return "";
        String value = configured.strip();
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
                throw new IllegalArgumentException("adresse sans hôte, ou avec un compte, une requête ou une ancre");
            }
        }
        catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("kex.ui.a2ui.explorer.base-url doit être une adresse http ou https", ex);
        }
        return value.replaceAll("/+$", "");
    }
}
