// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Le vocabulaire A2UI 1.0 dont Kex se sert, en un seul endroit : la version du protocole, les deux
 * catalogues, et la forme des messages. Une version suivante du protocole se change ici, pas dans
 * chaque présentateur.
 */
public final class A2ui {

    public static final String VERSION = "1.0";

    /** Le catalogue de base du protocole : {@code Text}, {@code Column}, {@code Row}, {@code Card}. */
    public static final String BASIC_CATALOG = "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json";

    /**
     * Le catalogue de Kex : ce que le catalogue de base ne sait pas dire — une mesure absente, une
     * couverture partielle, un verdict. Un identifiant, pas une adresse à télécharger (la
     * spécification le permet) ; sa définition est {@code a2ui/catalogs/kex/v1/catalog.json}.
     */
    public static final String KEX_CATALOG = "https://github.com/devdownin/Kex-anHarness/a2ui/catalogs/kex/v1/catalog.json";

    /** Le type de contenu d'un message A2UI, pour le transport A2A (phase 3). */
    public static final String MEDIA_TYPE = "application/a2ui+json";

    private A2ui() { }

    /**
     * Un seul message {@code createSurface} porte à la fois les composants et le modèle de données :
     * la spécification applique le modèle d'abord, si bien qu'aucun composant ne se lie à une donnée
     * encore absente.
     */
    public static Map<String, Object> createSurface(String surfaceId, List<Map<String, Object>> components,
                                                    Map<String, Object> dataModel) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("surfaceId", surfaceId);
        body.put("catalogId", KEX_CATALOG);
        body.put("components", List.copyOf(components));
        body.put("dataModel", dataModel);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("version", VERSION);
        message.put("createSurface", body);
        return message;
    }

    /** Une liaison au modèle de données : {@code {"@path": "/groups"}}, ou relative dans un modèle. */
    public static Map<String, Object> path(String pointer) {
        return Map.of("@path", pointer);
    }

    /** Un composant du catalogue de Kex, catalogue par défaut de la surface. */
    public static Map<String, Object> kex(String id, String type, Object... properties) {
        return component(id, type, null, properties);
    }

    /** Un composant du catalogue de base, qui le nomme puisqu'il n'est pas celui de la surface. */
    public static Map<String, Object> basic(String id, String type, Object... properties) {
        return component(id, type, BASIC_CATALOG, properties);
    }

    private static Map<String, Object> component(String id, String type, String catalog, Object... properties) {
        if (properties.length % 2 != 0) {
            throw new IllegalArgumentException("Propriétés par paires : " + id);
        }
        Map<String, Object> component = new LinkedHashMap<>();
        component.put("id", id);
        component.put("component", type);
        if (catalog != null) component.put("@catalogId", catalog);
        for (int i = 0; i < properties.length; i += 2) {
            component.put((String) properties[i], properties[i + 1]);
        }
        return component;
    }
}
