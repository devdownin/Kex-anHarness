// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.HashSet;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.ui.A2ui;

/**
 * Ce qu'un client A2A accepte de recevoir comme vues A2UI, lu sur le message qu'il envoie.
 *
 * <p>La règle est celle de l'extension A2A d'A2UI 1.0 : les capacités du client valent pour un tour,
 * elles voyagent dans {@code message.metadata["a2uiRendererCapabilities"]}, et un tour sans entrée
 * pour la version {@code 1.0} est un tour <em>sans</em> A2UI. Activer l'extension par l'en-tête
 * {@code X-A2A-Extensions} n'offre aucun catalogue ; une entrée d'une autre version est ignorée.
 *
 * <p>Un client doit annoncer les deux catalogues qu'emploie une vue de Kex : une vue dessinée avec la
 * moitié de ses composants se lirait comme complète.
 */
final class A2uiNegotiation {

    static final String CAPABILITIES = "a2uiRendererCapabilities";

    private A2uiNegotiation() { }

    /**
     * @param message le {@code message} A2A reçu
     * @return vrai si ce tour peut recevoir des parties {@code application/a2ui+json}
     */
    static boolean accepts(JsonNode message) {
        if (message == null || !message.isObject()) return false;
        Set<String> catalogs = new HashSet<>();
        collect(message.path("metadata"), catalogs);
        // Comme les SDK de l'extension : les métadonnées du message, puis celles de chaque partie.
        for (JsonNode part : message.path("parts")) {
            collect(part.path("metadata"), catalogs);
        }
        return catalogs.containsAll(A2ui.CATALOGS);
    }

    private static void collect(JsonNode metadata, Set<String> catalogs) {
        JsonNode version = metadata.path(CAPABILITIES).path(A2ui.VERSION);
        for (JsonNode id : version.path("supportedCatalogIds")) {
            if (id.isTextual()) catalogs.add(id.textValue());
        }
    }
}
