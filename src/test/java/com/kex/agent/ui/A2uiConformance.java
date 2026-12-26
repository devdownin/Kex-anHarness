// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Une vue respecte le protocole : la console n'affiche que ce que ses catalogues déclarent, et un
 * composant hors catalogue n'y serait qu'un trou. Partagé par les tests de chaque présentateur et
 * du composeur, qui ajoute le pied de vue.
 */
final class A2uiConformance {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Pattern UAX31 = Pattern.compile("^[\\p{IsAlphabetic}_][\\p{IsAlphabetic}\\p{IsDigit}_]*$");

    /** Le sous-ensemble du catalogue de base que Kex emploie, et ses propriétés obligatoires. */
    private static final Map<String, List<String>> BASIC = Map.of(
            "Text", List.of("text"), "Row", List.of("children"), "Column", List.of("children"), "Card", List.of("child"),
            "Button", List.of("child", "action"));

    private A2uiConformance() { }

    static void check(List<Map<String, Object>> components) {
        JsonNode catalog;
        try (InputStream in = A2uiConformance.class.getResourceAsStream("/a2ui/catalogs/kex/v1/catalog.json")) {
            catalog = JSON.readTree(in);
        }
        catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        assertThat(catalog.get("catalogId").asText()).isEqualTo(A2ui.KEX_CATALOG).isEqualTo(catalog.get("$id").asText());
        assertThat(catalog.get("protocolVersion").asText()).isEqualTo(A2ui.VERSION);

        Set<String> ids = new HashSet<>();
        for (Map<String, Object> component : components) {
            String type = (String) component.get("component");
            assertThat(ids.add((String) component.get("id"))).as("id en double").isTrue();
            assertThat((String) component.get("id")).matches(UAX31);
            if (A2ui.BASIC_CATALOG.equals(component.get("@catalogId"))) {
                assertThat(BASIC).as(type).containsKey(type);
                assertThat(component).as(type).containsKeys(BASIC.get(type).toArray(String[]::new));
            }
            else {
                JsonNode definition = catalog.path("components").path(type);
                assertThat(definition.isObject()).as("%s absent du catalogue Argos Supervisor", type).isTrue();
                definition.get("required").forEach(required -> assertThat(component).as(type).containsKey(required.asText()));
                Set<String> declared = new HashSet<>();
                definition.get("properties").fieldNames().forEachRemaining(declared::add);
                assertThat(declared).as(type).containsAll(component.keySet().stream().filter(k -> !k.equals("id")).toList());
                assertThat(catalog.path("$defs").path("anyComponent").toString()).as(type)
                        .contains("#/components/" + type);
            }
        }
        assertThat(ids).contains("root");
        for (Map<String, Object> component : components) {
            Object children = component.get("children");
            if (children instanceof List<?> list) list.forEach(child -> assertThat(ids).contains((String) child));
            if (children instanceof Map<?, ?> template) assertThat(ids).contains((String) template.get("componentId"));
            if (component.get("child") instanceof String child) assertThat(ids).contains(child);
        }
    }
}
