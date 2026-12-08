// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import com.kex.agent.agent.SurfaceComposer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

class A2uiSurfaceComposerTest {

    private final A2uiSurfaceComposer composer = new A2uiSurfaceComposer(List.of(new ConsumerLagPresenter()),
            new A2uiProperties(true, 50, 5));

    private static String fixture() throws IOException {
        try (InputStream in = A2uiSurfaceComposerTest.class.getResourceAsStream("/a2ui/kex_consumer_lag.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void la_vue_est_un_message_createSurface_a2ui_1_0_sur_le_catalogue_kex() throws IOException {
        var surface = composer.compose("kex_consumer_lag", fixture()).orElseThrow();

        assertThat(surface.tool()).isEqualTo("kex_consumer_lag");
        assertThat(surface.surfaceId()).matches("kex_[0-9a-f]{32}");
        assertThat(surface.messages()).hasSize(1);
        Map<String, Object> message = surface.messages().get(0);
        assertThat(message).containsEntry("version", "1.0").containsOnlyKeys("version", "createSurface");
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) message.get("createSurface");
        assertThat(body).containsEntry("surfaceId", surface.surfaceId()).containsEntry("catalogId", A2ui.KEX_CATALOG)
                .containsKeys("components", "dataModel");
    }

    @Test
    void deux_vues_n_ont_jamais_le_meme_identifiant() throws IOException {
        // La spécification refuse de recréer une surface existante : chaque vue est neuve.
        assertThat(composer.compose("kex_consumer_lag", fixture()).orElseThrow().surfaceId())
                .isNotEqualTo(composer.compose("kex_consumer_lag", fixture()).orElseThrow().surfaceId());
    }

    @Test
    void sans_presentateur_ou_sans_json_il_n_y_a_pas_de_vue() throws IOException {
        assertThat(composer.compose("kex_list_topics", fixture())).isEmpty();
        assertThat(composer.compose(null, fixture())).isEmpty();
        assertThat(composer.compose("kex_consumer_lag", null)).isEmpty();
        assertThat(composer.compose("kex_consumer_lag", " ")).isEmpty();
        assertThat(composer.compose("kex_consumer_lag", "Résultat stocké : 48 000 caractères")).isEmpty();
        assertThat(composer.compose("kex_consumer_lag", "[1,2]")).isEmpty();
        assertThat(composer.compose("kex_consumer_lag", "{" + " ".repeat(A2uiSurfaceComposer.MAX_RESULT_CHARACTERS) + "}"))
                .isEmpty();
    }

    @Configuration
    @EnableConfigurationProperties(A2uiProperties.class)
    @Import({A2uiSurfaceComposer.class, ConsumerLagPresenter.class})
    static class Wiring { }

    @Test
    void eteint_par_defaut_l_agent_n_a_aucun_composeur() {
        new ApplicationContextRunner().withUserConfiguration(Wiring.class)
                .run(context -> assertThat(context).doesNotHaveBean(SurfaceComposer.class));
        new ApplicationContextRunner().withUserConfiguration(Wiring.class)
                .withPropertyValues("kex.ui.a2ui.enabled=true", "kex.ui.a2ui.max-rows=20")
                .run(context -> {
                    assertThat(context).hasSingleBean(SurfaceComposer.class);
                    assertThat(context.getBean(A2uiProperties.class).maxRows()).isEqualTo(20);
                    assertThat(context.getBean(A2uiProperties.class).maxTables()).isEqualTo(5);
                });
        new ApplicationContextRunner().withUserConfiguration(Wiring.class)
                .withPropertyValues("kex.ui.a2ui.enabled=true", "kex.ui.a2ui.max-rows=0")
                .run(context -> assertThat(context).hasFailed());
    }
}
