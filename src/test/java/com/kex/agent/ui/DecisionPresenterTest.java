// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DecisionPresenterTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final A2uiProperties LIMITS = new A2uiProperties(true, 50, 5, Duration.ofMinutes(30));
    private final DecisionPresenter presenter = new DecisionPresenter();

    private static JsonNode fixture() throws IOException {
        try (InputStream in = DecisionPresenterTest.class.getResourceAsStream("/a2ui/pending_decisions.json")) {
            return JSON.readTree(in);
        }
    }

    private JsonNode model(JsonNode result, A2uiProperties limits) {
        return JSON.valueToTree(presenter.present(result, limits).orElseThrow().dataModel());
    }

    @Test
    void une_observation_sans_outil_cite_se_lit_comme_une_affirmation() throws IOException {
        JsonNode observations = model(fixture(), LIMITS).get("decisions").get(0).get("observations");

        assertThat(observations.get(0).get("source").asText()).isEqualTo("kex_consumer_lag");
        assertThat(observations.get(2).get("source").asText()).isEqualTo("affirmation, aucun outil cité");
    }

    @Test
    void les_arguments_figes_et_la_simulation_sont_ceux_de_la_decision() throws IOException {
        JsonNode first = model(fixture(), LIMITS).get("decisions").get(0);

        assertThat(first.get("id").asText()).isEqualTo("dec-7f3a");
        // L'appel exact : les arguments du modèle, puis ceux que la liaison fixe, avec leur origine.
        assertThat(first.get("call").asText()).isEqualTo(
                "Appel : kex_restart_consumer sur la connexion explorer · niveau N1.");
        assertThat(first.get("arguments").get(0)).isEqualTo(JSON.readTree(
                "{\"key\":\"groupId\",\"value\":\"billing-consumer\",\"origin\":\"proposé par le modèle\"}"));
        assertThat(first.get("arguments").get(2)).isEqualTo(JSON.readTree(
                "{\"key\":\"dryRun\",\"value\":\"false\",\"origin\":\"fixé par la liaison\"}"));
        assertThat(first.get("simulation").get(0).get("key").asText()).isEqualTo("partitions");
        assertThat(first.get("confidence")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":72}"));
        assertThat(first.get("expiresAt").get("value").asLong()).isEqualTo(1765191600000L);

        JsonNode second = model(fixture(), LIMITS).get("decisions").get(1);
        assertThat(second.get("argumentsNote").asText()).startsWith("Aucun argument");
        assertThat(second.get("call").asText()).startsWith("Aucun outil MCP lié");
        assertThat(second.get("simulationNote").asText()).startsWith("Aucune simulation");
        assertThat(second.get("observationsNote").asText()).startsWith("Aucune observation");
        assertThat(second.get("expiresAt").get("measured").asBoolean()).isFalse();
    }

    @Test
    void un_outil_myarchitec_gouverne_dit_sa_cible_et_un_commit_non_fige() throws IOException {
        JsonNode third = model(fixture(), LIMITS).get("decisions").get(2);

        assertThat(third.get("call").asText()).isEqualTo("Appel : run_static_analysis sur la connexion myarchitec"
                + " — outil réservé aux actions approuvées · niveau N2.");
        assertThat(third.get("highlights").get(1)).isEqualTo(JSON.readTree("{\"label\":\"Commit\","
                + "\"value\":\"non figé : l'état du dépôt au moment de l'exécution\",\"tone\":\"warning\"}"));
        assertThat(third.get("arguments").get(0).get("value").asText()).isEqualTo("[\"gitleaks\",\"semgrep\"]");
        assertThat(third.get("arguments").get(1).get("origin").asText()).isEqualTo("fixé par la liaison");
    }

    @Test
    void une_confiance_absente_n_est_jamais_zero() throws IOException {
        ObjectNode result = (ObjectNode) fixture();
        ((ObjectNode) result.get("data").get("decisions").get(0)).remove("confidence");

        JsonNode confidence = model(result, LIMITS).get("decisions").get(0).get("confidence");
        assertThat(confidence.get("measured").asBoolean()).isFalse();
        assertThat(confidence.has("value")).isFalse();
    }

    @Test
    void la_vue_ne_porte_aucun_bouton_d_ecriture_seulement_le_lien_vers_la_decision() throws IOException {
        var view = presenter.present(fixture(), LIMITS).orElseThrow();
        List<Map<String, Object>> buttons = view.components().stream()
                .filter(component -> "Button".equals(component.get("component"))).toList();

        assertThat(buttons).hasSize(1);
        assertThat((JsonNode) JSON.valueToTree(buttons.get(0).get("action")))
                .isEqualTo(JSON.readTree("{\"event\":{\"name\":\"open_decision\",\"context\":{\"decisionId\":{\"@path\":\"id\"}}}}"));
        assertThat(presenter.actions(DecisionPresenter.TOOL, fixture(), Map.of())).isEmpty();
    }

    @Test
    void sans_decision_la_vue_le_dit_et_au_dela_du_plafond_elle_compte_les_masquees() throws IOException {
        JsonNode none = JSON.readTree("{\"data\":{\"pending\":0,\"decisions\":[]}}");
        assertThat(model(none, LIMITS).get("summary").asText()).isEqualTo("Aucune décision n'attend de validation.");

        ObjectNode many = (ObjectNode) fixture();
        ((ObjectNode) many.get("data")).put("pending", 25);
        JsonNode model = model(many, new A2uiProperties(true, 50, 1, Duration.ofMinutes(30)));
        assertThat(model.get("decisions")).hasSize(1);
        assertThat(model.get("summary").asText()).startsWith("25 décisions attendent");
        assertThat(model.get("note").asText()).isEqualTo("24 décisions non affichées (plafond kex.ui.a2ui.max-tables)");
    }

    @Test
    void un_resultat_d_une_autre_forme_n_a_pas_de_vue() throws IOException {
        assertThat(presenter.present(JSON.readTree("{\"data\":{\"pending\":1}}"), LIMITS)).isEmpty();
        assertThat(presenter.present(null, LIMITS)).isEmpty();
    }

    @Test
    void la_vue_respecte_le_protocole_et_les_catalogues() throws IOException {
        A2uiConformance.check(presenter.present(fixture(), LIMITS).orElseThrow().components());
    }

    /** La vue que dessine {@code src/test/browser/a2ui.mjs}, figée ; {@code -Da2ui.regenerate=true} la réécrit. */
    @Test
    void la_vue_figee_pour_la_console_est_celle_que_le_presentateur_produit() throws IOException {
        var view = presenter.present(fixture(), LIMITS).orElseThrow();
        JsonNode actual = JSON.valueToTree(Map.of("components", view.components(), "dataModel", view.dataModel()));
        java.nio.file.Path file = java.nio.file.Path.of("src/test/resources/a2ui/pending_decisions.view.json");
        if (Boolean.getBoolean("a2ui.regenerate")) {
            java.nio.file.Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
        }
        assertThat(JSON.readTree(java.nio.file.Files.readString(file))).isEqualTo(actual);
    }
}
