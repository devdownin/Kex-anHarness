// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class McpResultTextTest {

    /** Copié d'une réponse réelle de MyArchitec lue à travers Spring AI 2.1.1. */
    @Test
    void retire_l_enveloppe_de_spring_ai() {
        assertThat(McpResultText.unwrap("[{\"text\":\"{\\\"name\\\":\\\"myarchitec-mcp\\\",\\\"tools\\\":2}\"}]"))
                .isEqualTo("{\"name\":\"myarchitec-mcp\",\"tools\":2}");
    }

    @Test
    void joint_plusieurs_textes_comme_le_catalogue() {
        assertThat(McpResultText.unwrap("[{\"type\":\"text\",\"text\":\"a\",\"annotations\":null},{\"text\":\"b\"}]"))
                .isEqualTo("a\nb");
    }

    /** Un seul niveau est retiré : une liste rendue par l'outil lui-même garde sa forme. */
    @Test
    void ne_deballe_qu_une_fois() {
        assertThat(McpResultText.unwrap("[{\"text\":\"[{\\\"text\\\":\\\"a\\\"}]\"}]")).isEqualTo("[{\"text\":\"a\"}]");
    }

    /** La forme de Spring AI 2.1.1 pour une connexion 2026-07-28 dont l'outil déclare une sortie. */
    @Test
    void retire_l_enveloppe_d_une_connexion_moderne() {
        assertThat(McpResultText.unwrap("{\"content\":[{\"type\":\"text\",\"text\":\"{\\\"lag\\\":2}\"}],"
                + "\"structuredContent\":{\"lag\":2}}")).isEqualTo("{\"lag\":2}");
        assertThat(McpResultText.unwrap("{\"content\":[],\"structuredContent\":{\"lag\":2}}")).isEqualTo("{\"lag\":2}");
        assertThat(McpResultText.unwrap("{\"content\":[{\"text\":\"pong\"}],\"structuredContent\":{\"result\":\"pong\"}}"))
                .isEqualTo("pong");
        assertThat(McpResultText.unwrap("{\"content\":[{\"text\":\"[1]\"}],\"structuredContent\":{\"result\":[1]}}"))
                .isEqualTo("[1]");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "{\"content\":[{\"text\":\"deux messages en retard\"}],\"structuredContent\":{\"lag\":2}}",
            "{\"content\":[{\"data\":\"aGk=\"}],\"structuredContent\":{\"lag\":2}}",
            "{\"content\":[],\"structuredContent\":[1]}", "{\"content\":[],\"structuredContent\":",
            "{\"structuredContent\":{\"lag\":2}}",
            "pong", "", "[]", "{\"text\":\"a\"}", "[{\"text\":", "[{\"text\":1}]",
            "[{\"text\":\"a\"},{\"data\":\"aGk=\",\"mimeType\":\"image/png\"}]",
            "[{\"text\":\"a\",\"topic\":\"orders\"}]", "[{\"type\":\"image\",\"text\":\"a\"}]"})
    void laisse_tout_autre_contenu_intact(String raw) {
        assertThat(McpResultText.unwrap(raw)).isEqualTo(raw);
    }
}
