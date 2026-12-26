// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@WebMvcTest(LlmViewController.class)
// Sécurité désactivée ici : elle a son propre test, ces cas visent le contrat HTTP.
@AutoConfigureMockMvc(addFilters = false)
class LlmViewControllerTest {

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    LlmViewService llm;

    @MockitoBean
    LlmCatalogService catalog;

    @Test
    void la_vue_rend_le_fournisseur_effectif_et_ses_avertissements() {
        given(llm.describe()).willReturn(new LlmView("openai", "OpenRouter",
                "anthropic/claude-sonnet-4.5", "https://openrouter.ai/api/v1", true, false, true,
                "OPENROUTER_API_KEY", 4096, 0.2, 20, "return_error_response", "PT2M", 40, false,
                "none", false, "prompt système", List.of("Passerelle hébergée")));

        var body = assertThat(mvc.get().uri("/api/agent/llm")).hasStatusOk().bodyJson();
        body.extractingPath("$.label").isEqualTo("OpenRouter");
        body.extractingPath("$.gateway").isEqualTo(true);
        body.extractingPath("$.warnings").asArray().hasSize(1);
    }

    @Test
    void un_catalogue_indisponible_reste_un_200_qui_dit_pourquoi() {
        // Une passerelle injoignable est une information d'exploitation : rendre un code d'erreur
        // ferait tomber le panneau au lieu de l'informer.
        given(catalog.models()).willReturn(
                LlmModels.unavailable("anthropic/claude-sonnet-4.5", "Passerelle injoignable"));

        var body = assertThat(mvc.get().uri("/api/agent/llm/models")).hasStatusOk().bodyJson();
        body.extractingPath("$.unavailable").isEqualTo("Passerelle injoignable");
        body.extractingPath("$.selected").isEqualTo("anthropic/claude-sonnet-4.5");
        body.extractingPath("$.models").asArray().isEmpty();
    }

    @Test
    void un_support_d_outils_non_annonce_se_serialise_nul_et_non_faux() {
        given(catalog.models()).willReturn(new LlmModels(
                List.of(new LlmModel("interne/muet", null, null, null, false)), "interne/muet", null));

        assertThat(mvc.get().uri("/api/agent/llm/models")).hasStatusOk().bodyJson()
                .extractingPath("$.models[0].toolCalling").isNull();
    }

    @Test
    void une_presence_de_cle_inconnue_se_serialise_nulle_et_non_fausse() {
        // Sérialisée à false, elle se lirait « aucune clé configurée » — une affirmation que
        // l'agent n'a pas les moyens de faire devant un fournisseur qu'il ne sait pas lire.
        given(llm.describe()).willReturn(new LlmView("ollama", "ollama", null, null, false, false, null,
                null, null, null, null, null, "PT2M", 40, false, "none", false, "prompt", List.of()));

        assertThat(mvc.get().uri("/api/agent/llm")).hasStatusOk().bodyJson()
                .extractingPath("$.apiKeyPresent").isNull();
    }

    @Test
    void le_palier_de_capacite_est_expose_sur_les_endpoints_de_routage() {
        var ep = new LlmView.RoutingEndpointView("local-small", "OLLAMA", "qwen2.5:7b",
                "http://localhost:11434", true, true, true, 16384, "CLOSED", "SMALL_LOCAL");
        var routing = new LlmView.RoutingView(true, List.of(), java.util.Map.of("CHAT", List.of("local-small")),
                List.of(ep));
        given(llm.describe()).willReturn(new LlmView("routing", "Routage par tâche", "qwen2.5:7b",
                "http://localhost:11434", false, true, true, "kex.models.endpoints.<nom>.api-key",
                2048, 0.2, 10, "return_error_response", "PT2M", 40, false, "none", false, "prompt",
                List.of(), routing));

        assertThat(mvc.get().uri("/api/agent/llm")).hasStatusOk().bodyJson()
                .extractingPath("$.routing.endpoints[0].tier").isEqualTo("SMALL_LOCAL");
    }
}
