// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.SurfaceComposer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class A2uiSurfaceComposerTest {

    private static final A2uiProperties PROPERTIES = new A2uiProperties(true, 50, 5, java.time.Duration.ofMinutes(30));

    private final A2uiActions actions = mock(A2uiActions.class);
    private final A2uiSurfaceComposer composer = new A2uiSurfaceComposer(
            List.of(new ConsumerLagPresenter(), new TracePresenter()), PROPERTIES, provider(null),
            Clock.fixed(Instant.parse("2026-12-08T10:15:30Z"), ZoneOffset.UTC));
    private final A2uiSurfaceComposer withActions = new A2uiSurfaceComposer(
            List.of(new ConsumerLagPresenter(), new TracePresenter()), PROPERTIES, provider(actions),
            Clock.fixed(Instant.parse("2026-12-08T10:15:30Z"), ZoneOffset.UTC));

    @SuppressWarnings("unchecked")
    private static ObjectProvider<A2uiActions> provider(A2uiActions bean) {
        ObjectProvider<A2uiActions> provider = mock(ObjectProvider.class);
        given(provider.getIfAvailable()).willReturn(bean);
        given(provider.getObject()).willReturn(bean);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(AgentEvent.Surface surface) {
        return (Map<String, Object>) surface.messages().get(0).get("createSurface");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> components(AgentEvent.Surface surface) {
        return (List<Map<String, Object>>) body(surface).get("components");
    }

    private static String fixture() throws IOException {
        return resource("/a2ui/kex_consumer_lag.json");
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = A2uiSurfaceComposerTest.class.getResourceAsStream(name)) {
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

    /** Un serveur ajouté dans la console préfixe ses outils : ils n'avaient aucune vue. */
    @Test
    void un_outil_prefixe_par_sa_connexion_a_la_meme_vue() throws IOException {
        assertThat(composer.compose("explorer__kex_consumer_lag", fixture())).isPresent();
        assertThat(composer.compose("explorer__inconnu", fixture())).isEmpty();
    }

    @Test
    void la_vue_ouvre_explorer_quand_son_adresse_est_configuree() throws IOException {
        var linked = new A2uiSurfaceComposer(List.of(new ConsumerLagPresenter()), PROPERTIES, provider(null),
                new ExplorerLinks(new ExplorerUiProperties("http://localhost:8080")), Clock.systemUTC());

        var components = components(linked.compose("kex_consumer_lag", fixture()).orElseThrow());

        assertThat(components).anySatisfy(c -> assertThat(c).containsEntry("component", "ExternalLink")
                .extractingByKey("href").asString().startsWith("http://localhost:8080/topic/"));
        A2uiConformance.check(components);
        assertThat(components(composer.compose("kex_consumer_lag", fixture()).orElseThrow()))
                .noneSatisfy(c -> assertThat(c).containsEntry("component", "ExternalLink"));
    }

    @Test
    void sans_proprietaire_ni_registre_la_vue_n_a_que_l_heure_du_releve() throws IOException {
        var surface = composer.compose(new SurfaceComposer.ToolOutcome("kex_consumer_lag", "{\"topic\":\"t\"}",
                fixture(), "equipe-a")).orElseThrow();

        assertThat(components(surface)).noneSatisfy(c -> assertThat(c).containsEntry("component", "Button"));
        assertThat(components(surface)).anySatisfy(c -> assertThat(c).containsEntry("component", "Freshness"));
        assertThat(body(surface).get("dataModel")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("observedAt", "2026-12-08T10:15:30Z");
        A2uiConformance.check(components(surface));
        verify(actions, never()).register(anyString(), anyString(), anyString(), anyList());
    }

    @Test
    @SuppressWarnings("unchecked")
    void les_boutons_offerts_sont_ceux_que_le_registre_admet_et_y_sont_retenus() throws IOException {
        given(actions.admissible(eq("kex_trace_key"), eq("equipe-a"), anyList()))
                .willAnswer(invocation -> invocation.getArgument(2));
        var surface = withActions.compose(new SurfaceComposer.ToolOutcome("kex_trace_key",
                "{\"value\":\"ORD-1042\"}", resource("/a2ui/kex_trace_key.json"), "equipe-a")).orElseThrow();

        assertThat(components(surface)).filteredOn(c -> "Button".equals(c.get("component")))
                .extracting(c -> c.get("id")).containsExactly("action_refresh", "action_resume");
        assertThat(components(surface)).filteredOn(c -> "root".equals(c.get("id"))).singleElement()
                .satisfies(root -> assertThat((List<Object>) root.get("children")).endsWith("footer"));
        A2uiConformance.check(components(surface));
        verify(actions).register(eq(surface.surfaceId()), eq("kex_trace_key"), eq("equipe-a"),
                argThat(list -> list.size() == 2 && list.get(0).arguments().equals(Map.of("value", "ORD-1042"))));
    }

    @Test
    void sans_proprietaire_aucune_action_n_est_demandee_au_registre() throws IOException {
        withActions.compose(new SurfaceComposer.ToolOutcome("kex_consumer_lag", "{}", fixture(), null)).orElseThrow();

        verify(actions, never()).admissible(anyString(), any(), anyList());
    }

    @Test
    void des_arguments_illisibles_ne_se_relancent_pas() {
        assertThat(A2uiSurfaceComposer.arguments(null)).isNull();
        assertThat(A2uiSurfaceComposer.arguments(" ")).isNull();
        assertThat(A2uiSurfaceComposer.arguments("[1]")).isNull();
        assertThat(A2uiSurfaceComposer.arguments("{pas du json")).isNull();
        assertThat(A2uiSurfaceComposer.arguments("{\"minutes\":15}")).containsEntry("minutes", 15);
    }

    @Configuration
    @EnableConfigurationProperties({A2uiProperties.class, ExplorerUiProperties.class})
    @Import({A2uiSurfaceComposer.class, ExplorerLinks.class, ConsumerLagPresenter.class, A2uiActions.class})
    static class Wiring { }

    @Test
    void eteint_par_defaut_l_agent_n_a_aucun_composeur() {
        new ApplicationContextRunner().withUserConfiguration(Wiring.class)
                .run(context -> assertThat(context).doesNotHaveBean(SurfaceComposer.class)
                        .doesNotHaveBean(A2uiActions.class));
        new ApplicationContextRunner().withUserConfiguration(Wiring.class)
                .withPropertyValues("kex.ui.a2ui.enabled=true", "kex.ui.a2ui.max-rows=20")
                .run(context -> {
                    assertThat(context).hasSingleBean(SurfaceComposer.class).hasSingleBean(A2uiActions.class);
                    assertThat(context.getBean(A2uiProperties.class).maxRows()).isEqualTo(20);
                    assertThat(context.getBean(A2uiProperties.class).maxTables()).isEqualTo(5);
                });
        new ApplicationContextRunner().withUserConfiguration(Wiring.class)
                .withPropertyValues("kex.ui.a2ui.enabled=true", "kex.ui.a2ui.max-rows=0")
                .run(context -> assertThat(context).hasFailed());
    }
}
