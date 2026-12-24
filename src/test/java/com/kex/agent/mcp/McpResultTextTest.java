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

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {
            "pong", "", "[]", "{\"text\":\"a\"}", "[{\"text\":", "[{\"text\":1}]",
            "[{\"text\":\"a\"},{\"data\":\"aGk=\",\"mimeType\":\"image/png\"}]",
            "[{\"text\":\"a\",\"topic\":\"orders\"}]", "[{\"type\":\"image\",\"text\":\"a\"}]"})
    void laisse_tout_autre_contenu_intact(String raw) {
        assertThat(McpResultText.unwrap(raw)).isEqualTo(raw);
    }
}
