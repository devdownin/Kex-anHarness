// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class A2uiTest {

    @Test
    @SuppressWarnings("unchecked")
    void sans_actions_les_boutons_leurs_libelles_et_leurs_mentions_disparaissent_le_reste_est_recopie() {
        Map<String, Object> view = A2ui.createSurface("s", List.of(
                A2ui.basic("root", "Column", "children", List.of("table", "footer")),
                A2ui.kex("table", "DataTable", "rows", A2ui.path("/rows"), "columns", List.of()),
                A2ui.basic("details", "Column", "children", Map.of("path", "/d", "componentId", "table")),
                A2ui.basic("b", "Button", "child", "b_label", "action", Map.of("event", Map.of("name", "refresh"))),
                A2ui.basic("b_label", "Text", "text", "Rafraîchir"),
                A2ui.basic("footer", "Row", "children", List.of("b"))), Map.of("rows", List.of()));
        Map<String, Object> other = Map.of("version", "1.0", "deleteSurface", Map.of("surfaceId", "s"));

        List<Map<String, Object>> stripped = A2ui.withoutActions(List.of(view, other));

        List<Map<String, Object>> components = (List<Map<String, Object>>) ((Map<String, Object>) stripped.get(0)
                .get("createSurface")).get("components");
        assertThat(components).extracting(c -> c.get("id")).containsExactly("root", "table", "details", "footer");
        assertThat(components.get(3).get("children")).isEqualTo(List.of());
        assertThat(components.get(2).get("children")).isEqualTo(Map.of("path", "/d", "componentId", "table"));
        assertThat(((Map<String, Object>) stripped.get(0).get("createSurface")).get("dataModel"))
                .isEqualTo(Map.of("rows", List.of()));
        assertThat(stripped.get(1)).isSameAs(other);
        // L'original n'est pas touché : la console garde ses boutons.
        assertThat((List<?>) ((Map<String, Object>) view.get("createSurface")).get("components")).hasSize(6);
    }
}
