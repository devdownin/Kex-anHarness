// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConsumerLagPresenterTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final A2uiProperties LIMITS = new A2uiProperties(true, 50, 5);
    private final ConsumerLagPresenter presenter = new ConsumerLagPresenter();

    private static JsonNode fixture() throws IOException {
        try (InputStream in = ConsumerLagPresenterTest.class.getResourceAsStream("/a2ui/kex_consumer_lag.json")) {
            return JSON.readTree(in);
        }
    }

    /** Le modèle tel que le client le recevra : relu en JSON, comme après le passage par le flux. */
    private JsonNode model(JsonNode result, A2uiProperties limits) {
        return JSON.valueToTree(presenter.present(result, limits).orElseThrow().dataModel());
    }

    @Test
    void une_mesure_absente_reste_non_mesuree_avec_la_raison_de_l_outil_jamais_zero() throws IOException {
        JsonNode stalled = model(fixture(), LIMITS).get("groups").get(0);

        assertThat(stalled.get("groupId").asText()).isEqualTo("billing-consumer");
        assertThat(stalled.get("recordLag")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":40000}"));
        assertThat(stalled.get("lagMs").get("measured").asBoolean()).isFalse();
        assertThat(stalled.get("lagMs").has("value")).isFalse();
        assertThat(stalled.get("lagMs").get("reason").asText()).contains("retention");
    }

    @Test
    void un_champ_que_l_outil_n_a_pas_rendu_devient_non_mesure() {
        assertThat(ConsumerLagPresenter.measured(null)).containsEntry("measured", false)
                .containsEntry("reason", "absent du résultat de l'outil").doesNotContainKey("value");
        assertThat(ConsumerLagPresenter.measured(JSON.getNodeFactory().nullNode())).containsEntry("measured", false);
        // Une mesure déclarée sans valeur n'en est pas une.
        assertThat(ConsumerLagPresenter.measured(JSON.createObjectNode().put("measured", true)))
                .containsEntry("measured", false);
        assertThat(ConsumerLagPresenter.measured(JSON.createObjectNode().put("measured", false)))
                .containsEntry("reason", "raison non donnée par l'outil");
        assertThat(ConsumerLagPresenter.measured(JSON.getNodeFactory().numberNode(7)))
                .containsEntry("measured", true).containsEntry("value", 7);
    }

    @Test
    void ce_qui_demande_une_action_vient_d_abord_et_le_verdict_reste_celui_de_l_outil() throws IOException {
        JsonNode groups = model(fixture(), LIMITS).get("groups");

        assertThat(groups).extracting(group -> group.get("verdict").asText())
                .containsExactly("STALLED", "UNKNOWN", "CAUGHT_UP");
        assertThat(groups).extracting(group -> group.get("tone").asText()).containsExactly("danger", "unknown", "ok");
        // L'erreur de lecture prime : c'est elle qui dit pourquoi tout manque.
        assertThat(groups.get(1).get("note").asText()).startsWith("Lecture impossible : TimeoutException");
    }

    @Test
    void les_partitions_vont_du_plus_grand_retard_au_plus_petit_les_non_mesurees_en_dernier() throws IOException {
        JsonNode details = model(fixture(), LIMITS).get("details");

        assertThat(details).hasSize(1);
        assertThat(details.get(0).get("title").asText()).isEqualTo("Partitions de billing-consumer");
        assertThat(details.get(0).get("rows")).extracting(row -> row.get("partition").asInt()).containsExactly(2, 0, 1);
        assertThat(details.get(0).get("rows").get(2).get("committedOffset").get("measured").asBoolean()).isFalse();
    }

    @Test
    void la_couverture_et_les_avertissements_accompagnent_le_tableau() throws IOException {
        JsonNode model = model(fixture(), LIMITS);

        assertThat(model.get("coverage").get("stopReason").asText()).isEqualTo("TIME_BUDGET");
        // Arrêté sur le budget de temps : partiel, même sans source nommée comme non lue.
        assertThat(model.get("coverage").get("complete").asBoolean()).isFalse();
        // Un jeton de reprise n'a rien à faire sous les yeux de l'opérateur.
        assertThat(model.get("coverage").has("resumeToken")).isFalse();
        assertThat(model.get("warnings").get(0).get("message").asText()).contains("could not be described");
        assertThat(model.get("truncated").asBoolean()).isFalse();
        assertThat(model.get("summary").asText()).isEqualTo("3 groupes examinés sur 3 lisant ce topic (12 dans le cluster)");
        assertThat(model.get("worstVerdict").asText()).isEqualTo("STALLED");
    }

    @Test
    void complet_seulement_sur_exhausted_et_sans_source_non_lue() throws IOException {
        ObjectNode result = (ObjectNode) fixture();
        ObjectNode coverage = (ObjectNode) result.get("coverage");
        coverage.put("stopReason", "EXHAUSTED");
        assertThat(model(result, LIMITS).get("coverage").get("complete").asBoolean()).isTrue();

        coverage.putArray("topicsNotReached").add("billing.events");
        JsonNode partial = model(result, LIMITS).get("coverage");
        assertThat(partial.get("complete").asBoolean()).isFalse();
        assertThat(partial.get("notReached")).extracting(JsonNode::asText).containsExactly("billing.events");
    }

    @Test
    void un_resultat_sans_couverture_le_dit_plutot_que_d_en_inventer_une() throws IOException {
        ObjectNode result = (ObjectNode) fixture();
        result.remove("coverage");

        assertThat(model(result, LIMITS).get("coverage").isNull()).isTrue();
    }

    @Test
    void les_plafonds_d_affichage_disent_ce_qu_ils_masquent() throws IOException {
        JsonNode model = model(fixture(), new A2uiProperties(true, 1, 0));

        assertThat(model.get("groups")).hasSize(1);
        assertThat(model.get("groupsNote").asText()).isEqualTo("2 groupes non affichés (plafond kex.ui.a2ui.max-rows)");
        assertThat(model.get("details")).isEmpty();
        assertThat(model.get("detailsNote").asText()).isEqualTo("1 détail de partitions non affiché (plafond kex.ui.a2ui.max-tables)");

        JsonNode capped = model(fixture(), new A2uiProperties(true, 2, 5)).get("details").get(0);
        assertThat(capped.get("rows")).hasSize(2);
        assertThat(capped.get("note").asText()).isEqualTo("1 partition non affichée (plafond kex.ui.a2ui.max-rows)");
    }

    @Test
    void un_seul_groupe_met_ses_deux_mesures_en_avant() throws IOException {
        ObjectNode result = (ObjectNode) fixture();
        var groups = (com.fasterxml.jackson.databind.node.ArrayNode) result.get("data").get("groups");
        groups.remove(2);
        groups.remove(0);

        var view = presenter.present(result, LIMITS).orElseThrow();
        JsonNode single = JSON.valueToTree(view.dataModel()).get("single");

        assertThat(single.get("recordLag").get("value").asLong()).isEqualTo(40000);
        assertThat(single.get("lagMs").get("measured").asBoolean()).isFalse();
        assertThat(view.components()).anySatisfy(c -> assertThat(c).containsEntry("component", "MeasuredValue"));
        // Plusieurs groupes : pas de mesure mise en avant, elle ne dirait pas de quel groupe elle parle.
        assertThat(presenter.present(fixture(), LIMITS).orElseThrow().components())
                .noneSatisfy(c -> assertThat(c).containsEntry("component", "MeasuredValue"));
    }

    @Test
    void un_resultat_d_une_autre_forme_n_a_pas_de_vue() throws IOException {
        assertThat(presenter.present(JSON.readTree("{\"data\":{\"topic\":\"t\"}}"), LIMITS)).isEmpty();
        assertThat(presenter.present(JSON.readTree("{\"groups\":[]}"), LIMITS)).isEmpty();
        assertThat(presenter.present(JSON.readTree("{\"data\":[]}"), LIMITS)).isEmpty();
        assertThat(presenter.present(null, LIMITS)).isEmpty();
    }

    @Test
    void un_verdict_inconnu_ou_absent_se_lit_unknown() throws IOException {
        JsonNode result = JSON.readTree("""
                {"data":{"groups":[{"groupId":"g","verdict":"NEW_VERDICT"},{"verdict":null}]}}""");
        JsonNode model = model(result, LIMITS);

        assertThat(model.get("worstVerdict").asText()).isEqualTo("UNKNOWN");
        assertThat(model.get("topic").asText()).isEqualTo("topic non précisé");
        assertThat(model.get("groups")).extracting(g -> g.get("tone").asText()).containsOnly("unknown");
        assertThat(model.get("groups").get(0).get("verdict").asText()).isEqualTo("NEW_VERDICT");
        assertThat(model.get("groups").get(1).get("groupId").asText()).isEqualTo("groupe sans nom");
        assertThat(model.get("summary").asText()).isEqualTo("2 groupes examinés");
    }

    /**
     * La vue que le test navigateur ({@code src/test/browser/a2ui.mjs}) dessine est celle-ci, figée :
     * sans ce contrôle, la console serait testée contre une vue que le serveur ne produit plus.
     * {@code -Da2ui.regenerate=true} la réécrit après un changement voulu.
     */
    @Test
    void la_vue_figee_pour_la_console_est_celle_que_le_presentateur_produit() throws IOException {
        var view = presenter.present(fixture(), LIMITS).orElseThrow();
        JsonNode actual = JSON.valueToTree(Map.of("components", view.components(), "dataModel", view.dataModel()));
        java.nio.file.Path file = java.nio.file.Path.of("src/test/resources/a2ui/kex_consumer_lag.view.json");
        if (Boolean.getBoolean("a2ui.regenerate")) {
            java.nio.file.Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
        }
        assertThat(JSON.readTree(java.nio.file.Files.readString(file))).isEqualTo(actual);
    }

    // ── La vue respecte le protocole : la console n'affiche que ce que ses catalogues déclarent ──

    private static final Pattern UAX31 = Pattern.compile("^[\\p{IsAlphabetic}_][\\p{IsAlphabetic}\\p{IsDigit}_]*$");

    /** Le sous-ensemble du catalogue de base que Kex emploie, et ses propriétés obligatoires. */
    private static final Map<String, List<String>> BASIC = Map.of(
            "Text", List.of("text"), "Row", List.of("children"), "Column", List.of("children"), "Card", List.of("child"));

    @Test
    void chaque_composant_existe_dans_son_catalogue_avec_ses_proprietes_obligatoires() throws IOException {
        JsonNode catalog;
        try (InputStream in = getClass().getResourceAsStream("/a2ui/catalogs/kex/v1/catalog.json")) {
            catalog = JSON.readTree(in);
        }
        assertThat(catalog.get("catalogId").asText()).isEqualTo(A2ui.KEX_CATALOG).isEqualTo(catalog.get("$id").asText());
        assertThat(catalog.get("protocolVersion").asText()).isEqualTo(A2ui.VERSION);

        for (Map<String, Object> component : presenter.present(fixture(), LIMITS).orElseThrow().components()) {
            String type = (String) component.get("component");
            assertThat((String) component.get("id")).matches(UAX31);
            if (A2ui.BASIC_CATALOG.equals(component.get("@catalogId"))) {
                assertThat(BASIC).as(type).containsKey(type);
                assertThat(component).as(type).containsKeys(BASIC.get(type).toArray(String[]::new));
            }
            else {
                JsonNode definition = catalog.path("components").path(type);
                assertThat(definition.isObject()).as("%s absent du catalogue Kex", type).isTrue();
                definition.get("required").forEach(required -> assertThat(component).as(type).containsKey(required.asText()));
                Set<String> declared = new HashSet<>();
                definition.get("properties").fieldNames().forEachRemaining(declared::add);
                assertThat(declared).as(type).containsAll(component.keySet().stream().filter(k -> !k.equals("id")).toList());
            }
        }
    }

    @Test
    void l_arbre_a_une_racine_et_chaque_enfant_cite_existe() throws IOException {
        var components = presenter.present(fixture(), LIMITS).orElseThrow().components();
        Set<String> ids = new HashSet<>();
        components.forEach(c -> assertThat(ids.add((String) c.get("id"))).as("id en double").isTrue());

        assertThat(ids).contains("root");
        for (Map<String, Object> component : components) {
            Object children = component.get("children");
            if (children instanceof List<?> list) list.forEach(child -> assertThat(ids).contains((String) child));
            if (children instanceof Map<?, ?> template) assertThat(ids).contains((String) template.get("componentId"));
            if (component.get("child") instanceof String child) assertThat(ids).contains(child);
        }
    }
}
