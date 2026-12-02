// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.ConnectionTrackingToolNames;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.McpConnectionInfo;

import static org.assertj.core.api.Assertions.assertThat;

class DeclaredToolHintsTest {

    private static final String WRITE = "kafka_explorer__kex_reset_offsets";

    @Test
    void seule_une_declaration_explicite_rend_un_outil_mutant() {
        assertThat(DeclaredToolHints.declaresMutation(null)).isFalse();
        assertThat(DeclaredToolHints.declaresMutation(Map.of())).isFalse();
        assertThat(DeclaredToolHints.declaresMutation(Map.of("readOnlyHint", true))).isFalse();
        assertThat(DeclaredToolHints.declaresMutation(Map.of("readOnlyHint", false))).isTrue();
        assertThat(DeclaredToolHints.declaresMutation(Map.of("destructiveHint", true))).isTrue();
        // destructiveHint ne vaut que hors lecture : readOnlyHint=true l'emporte.
        assertThat(DeclaredToolHints.declaresMutation(Map.of("readOnlyHint", true, "destructiveHint", true))).isFalse();
        assertThat(DeclaredToolHints.declaresMutation(Map.of("destructiveHint", false))).isFalse();
    }

    @Test
    void une_nouvelle_declaration_en_lecture_rend_la_main_a_la_regle() {
        DeclaredToolHints hints = new DeclaredToolHints();
        hints.record(WRITE, Map.of("readOnlyHint", false));
        assertThat(hints.declaredMutating(WRITE)).isTrue();
        hints.record(WRITE, Map.of("readOnlyHint", true));
        assertThat(hints.declaredMutating(WRITE)).isFalse();
        assertThat(hints.declaredMutating(null)).isFalse();
        hints.record(null, Map.of("readOnlyHint", false));
    }

    @Test
    void un_serveur_qui_declare_l_outil_mutant_retire_la_lecture_que_la_regle_accordait() {
        var rules = Map.of(WRITE, new ToolControlProperties.Rule(false, true, Map.of(), Map.of()),
                "kafka_explorer__kex_list_topics", new ToolControlProperties.Rule(false, true, Map.of(), Map.of()));
        var policy = new ToolInvocationPolicy(new ToolControlProperties(false, 3, 256, 1000, rules, List.of()),
                new ObjectMapper());
        DeclaredToolHints hints = new DeclaredToolHints();
        policy.hints(hints);
        assertThat(policy.isReadOnly(WRITE)).isTrue();

        hints.record(WRITE, Map.of("readOnlyHint", false, "destructiveHint", true));

        assertThat(policy.isReadOnly(WRITE)).isFalse();
        // Une déclaration ne s'accorde rien : sans règle, un outil « lecture » selon son serveur ne l'est pas.
        hints.record("kafka_explorer__kex_unknown", Map.of("readOnlyHint", true));
        assertThat(policy.isReadOnly("kafka_explorer__kex_unknown")).isFalse();
        // Un outil sans annotation garde le statut que l'opérateur lui a donné.
        hints.record("kafka_explorer__kex_list_topics", Map.of());
        assertThat(policy.isReadOnly("kafka_explorer__kex_list_topics")).isTrue();
    }

    @Test
    void le_cache_ne_rejoue_pas_un_outil_que_son_serveur_declare_mutant_et_vide_sa_connexion() {
        var cache = new ToolReadCache(new ToolReadCacheProperties(true, 100, 1000, Set.of(),
                Map.of("kex_reset_offsets", Duration.ofSeconds(60), "kex_list_topics", Duration.ofSeconds(60))),
                java.time.Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), java.time.ZoneOffset.UTC), null,
                tool -> tool.startsWith("kafka_explorer__") ? Optional.of("kafka-explorer") : Optional.empty());
        DeclaredToolHints hints = new DeclaredToolHints();
        cache.hints(hints);
        String topics = "kafka_explorer__kex_list_topics";
        cache.store(topics, "{}", Map.of(), "[orders]");
        hints.record(WRITE, Map.of("readOnlyHint", false));

        cache.store(WRITE, "{}", Map.of(), "ok");

        assertThat(cache.lookup(WRITE, "{}", Map.of())).isEmpty();
        // L'écriture a pu changer ce que sa connexion rend : la liste gardée est oubliée.
        assertThat(cache.lookup(topics, "{}", Map.of())).isEmpty();
        assertThat(cache.size()).isZero();
    }

    @Test
    void le_generateur_de_noms_note_la_declaration_sous_le_nom_que_lisent_les_regles() {
        DeclaredToolHints hints = new DeclaredToolHints();
        var names = new ConnectionTrackingToolNames().withHints(hints);
        var info = new McpConnectionInfo(null, new McpSchema.Implementation("spring-ai-mcp-client - kafka-explorer", "1"), null);
        var write = McpSchema.Tool.builder().name("kex_reset_offsets")
                .annotations(new McpSchema.ToolAnnotations(null, false, true, null, null, null)).build();
        var read = McpSchema.Tool.builder().name("kex_list_topics").build();

        String writeName = names.prefixedToolName(info, write);
        String readName = names.prefixedToolName(info, read);

        assertThat(hints.declaredMutating(writeName)).isTrue();
        assertThat(hints.declaredMutating(readName)).isFalse();
    }
}
