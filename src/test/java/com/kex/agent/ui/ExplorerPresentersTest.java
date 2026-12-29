// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Les vues d'Argos Explorer et d'Argos RAG. Les résultats {@code kex_topic_activity},
 * {@code kex_cluster_health}, {@code kex_process_health}, {@code kex_diagnose_consumer} et
 * {@code kex_sql_query} ont été relevés sur Argos Explorer 2.33.1 devant un vrai broker ; ceux des
 * métriques et des passages sont écrits d'après les types que ces serveurs sérialisent.
 */
class ExplorerPresentersTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final A2uiProperties LIMITS = new A2uiProperties(true, 50, 5, Duration.ofMinutes(30));
    private static final A2uiProperties TIGHT = new A2uiProperties(true, 1, 1, Duration.ofMinutes(30));
    private static final ExplorerLinks LINKS = new ExplorerLinks(new ExplorerUiProperties("https://explorer.example/"));
    private static final List<SurfacePresenter> PRESENTERS = List.of(new TopicActivityPresenter(LINKS),
            new MetricSeriesPresenter(), new ClusterHealthPresenter(), new ConsumerDiagnosisPresenter(),
            new ProcessHealthPresenter(), new SqlResultPresenter(), new KnowledgePassagesPresenter());

    private static ObjectNode fixture(String tool) throws IOException {
        try (InputStream in = ExplorerPresentersTest.class.getResourceAsStream("/a2ui/" + tool + ".json")) {
            return (ObjectNode) JSON.readTree(in);
        }
    }

    private static SurfacePresenter presenter(String tool) {
        return PRESENTERS.stream().filter(p -> p.tools().contains(tool)).findFirst().orElseThrow();
    }

    private static JsonNode model(String tool, JsonNode result, A2uiProperties limits) {
        return JSON.valueToTree(presenter(tool).present(result, limits).orElseThrow().dataModel());
    }

    /** {@code -Da2ui.regenerate=true} réécrit la vue que le test navigateur dessine. */
    @ParameterizedTest
    @ValueSource(strings = {"kex_topic_activity", "kex_metric_history", "kex_forecast_metric", "kex_cluster_health",
            "kex_diagnose_consumer", "kex_process_health", "kex_sql_query", "spectra_search"})
    void chaque_vue_respecte_le_catalogue_et_reste_celle_que_la_console_dessine(String tool) throws IOException {
        var view = presenter(tool).present(fixture(tool), LIMITS).orElseThrow();
        A2uiConformance.check(view.components());
        JsonNode actual = JSON.readTree(JSON.writeValueAsString(
                Map.of("components", view.components(), "dataModel", view.dataModel())));
        Path frozen = Path.of("src/test/resources/a2ui/" + tool + ".view.json");
        if (Boolean.getBoolean("a2ui.regenerate")) {
            Files.writeString(frozen, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
        }
        assertThat(actual).isEqualTo(JSON.readTree(frozen.toFile()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"kex_topic_activity", "kex_metric_history", "kex_forecast_metric", "kex_cluster_health",
            "kex_diagnose_consumer", "kex_process_health", "kex_sql_query"})
    void le_bouton_relance_l_outil_appele_avec_ses_arguments_et_n_existe_pas_sans_eux(String tool) {
        assertThat(presenter(tool).actions(tool, null, Map.of("a", 1)))
                .containsExactly(new SurfaceAction(SurfaceAction.REFRESH, "Rafraîchir", tool, Map.of("a", 1)));
        assertThat(presenter(tool).actions(tool, null, null)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"data\":null}", "{\"data\":{}}", "{\"data\":\"texte\"}", "{\"data\":{\"rows\":[]}}"})
    void un_resultat_d_une_autre_forme_n_a_pas_de_vue(String result) throws IOException {
        JsonNode node = JSON.readTree(result);
        assertThat(PRESENTERS).allSatisfy(presenter -> {
            assertThat(presenter.present(node, LIMITS)).isEmpty();
            assertThat(presenter.present(null, LIMITS)).isEmpty();
        });
    }

    @Test
    void une_activite_non_lue_n_a_ni_point_ni_zero() throws IOException {
        ObjectNode result = fixture("kex_topic_activity");
        ObjectNode topic = (ObjectNode) result.get("data").get(0);
        topic.put("partitionsMeasured", 0).put("offsetsProduced", 0).put("complete", false).put("note", "broker injoignable");
        JsonNode model = model("kex_topic_activity", result, LIMITS);

        assertThat(model.get("topics").get(0).get("produced").get("measured").asBoolean()).isFalse();
        assertThat(model.get("topics").get(0).get("produced").get("reason").asText()).isEqualTo("broker injoignable");
        assertThat(model.get("topics").get(0).get("silentBuckets").isNull()).isTrue();
        assertThat(model.get("charts").get(0).get("series").get(0).get("points")).isEmpty();
        assertThat(model.get("charts").get(0).get("empty").asText()).contains("pas une absence");
    }

    @Test
    void une_lecture_partielle_se_dit_un_minimum() throws IOException {
        ObjectNode result = fixture("kex_topic_activity");
        ((ObjectNode) result.get("data").get(0)).put("partitionsMeasured", 2).put("complete", false);
        JsonNode model = model("kex_topic_activity", result, LIMITS);

        assertThat(model.get("topics").get(0).get("reading").asText())
                .isEqualTo("2 partitions lues sur 3 : ces comptes sont un minimum.");
        assertThat(model.get("topics").get(0).get("silentBuckets").isNull()).as("un silence partiel n'est pas prouvé").isTrue();
        assertThat(model.get("charts").get(0).get("note").asText()).contains("tranche de 1 min", "minimum");
        assertThat(model.get("topics").get(1).get("reading").asText()).isEqualTo("Complète");
    }

    @Test
    void les_plafonds_disent_ce_qu_ils_masquent() throws IOException {
        JsonNode activity = model("kex_topic_activity", fixture("kex_topic_activity"), TIGHT);
        assertThat(activity.get("topicsNote").asText()).startsWith("2 topics non affichés");
        assertThat(activity.get("chartsNote").asText()).startsWith("2 graphiques non affichés");
        assertThat(model("kex_process_health", fixture("kex_process_health"), TIGHT).get("chartsNote").asText())
                .startsWith("1 graphique non affiché");
        assertThat(model("kex_sql_query", fixture("kex_sql_query"), TIGHT).get("note").asText())
                .startsWith("7 lignes non affichées");
        assertThat(model("spectra_search", fixture("spectra_search"), TIGHT).get("passagesNote").asText())
                .startsWith("1 passage non affiché");
    }

    @Test
    void une_valeur_manquante_interrompt_la_courbe() throws IOException {
        JsonNode points = model("kex_metric_history", fixture("kex_metric_history"), LIMITS).at("/chart/series/0/points");
        assertThat(points).hasSize(24);
        assertThat(points.get(5).get("value").isNull()).isTrue();
    }

    @Test
    void seule_une_prevision_calibree_a_une_bande() throws IOException {
        ObjectNode result = fixture("kex_forecast_metric");
        JsonNode calibrated = model("kex_forecast_metric", result, LIMITS).get("chart");
        assertThat(calibrated.get("band")).hasSize(12);
        assertThat(calibrated.get("note").asText()).contains("q10 à q90", "Mode observation");

        ((ObjectNode) result.at("/data/value")).put("strategy", "LAST_VALUE").put("state", "DEGRADED").put("visibility", "ACTIVE");
        JsonNode fallback = model("kex_forecast_metric", result, LIMITS);
        assertThat(fallback.at("/chart/band")).isEmpty();
        assertThat(fallback.at("/chart/note").asText()).contains("LAST_VALUE", "sans intervalle").doesNotContain("Mode observation");
        assertThat(fallback.get("tone").asText()).isEqualTo("warning");

        ((ObjectNode) result.at("/data/value")).putNull("forecast");
        assertThat(model("kex_forecast_metric", result, LIMITS).at("/chart/note").asText()).contains("Aucune prévision");
    }

    @Test
    void une_metrique_non_mesuree_dit_pourquoi() throws IOException {
        JsonNode model = model("kex_metric_history",
                JSON.readTree("{\"data\":{\"value\":null,\"measured\":false,\"reason\":\"no durable forecast\"}}"), LIMITS);
        assertThat(model.get("verdict").asText()).isEqualTo("NON MESURÉ");
        assertThat(model.get("reason").asText()).isEqualTo("no durable forecast");
        assertThat(model.at("/chart/series/0/points")).isEmpty();
    }

    @Test
    void un_cluster_garde_le_verdict_de_l_outil_et_nomme_les_topics_touches() throws IOException {
        ObjectNode result = fixture("kex_cluster_health");
        ObjectNode data = (ObjectNode) result.get("data");
        data.put("verdict", "DEGRADED");
        ((ObjectNode) data.get("offlinePartitions")).put("topicsTruncated", true).putArray("topics").add("orders").add("billing");
        ((ObjectNode) data.get("offlinePartitions").get("partitions")).put("measured", false).putNull("value").put("reason", "timeout");
        JsonNode model = model("kex_cluster_health", result, LIMITS);

        assertThat(model.get("tone").asText()).isEqualTo("warning");
        assertThat(model.get("checks").get(0).get("topics").asText()).isEqualTo("orders, billing… (liste incomplète)");
        assertThat(model.get("checks").get(0).get("partitions").get("reason").asText()).isEqualTo("timeout");
    }

    @Test
    void un_diagnostic_signale_les_partitions_sans_offset() throws IOException {
        ObjectNode result = fixture("kex_diagnose_consumer");
        ((ObjectNode) result.get("data")).put("partitionsWithoutCommit", 2).put("verdict", "REBALANCING");
        JsonNode model = model("kex_diagnose_consumer", result, LIMITS);
        assertThat(model.get("commits").asText()).isEqualTo("État du groupe : EMPTY · 2 partitions sans offset validé");
        assertThat(model.get("tone").asText()).isEqualTo("warning");
    }

    @Test
    void une_cellule_sql_garde_ses_chiffres_et_distingue_null() throws IOException {
        ObjectNode result = fixture("kex_sql_query");
        ObjectNode data = (ObjectNode) result.get("data");
        ArrayNode columns = data.putArray("columns");
        for (int i = 0; i < 14; i++) columns.add("col" + i);
        ObjectNode row = data.putArray("rows").addObject();
        row.put("col0", new java.math.BigDecimal("12345678901234567.8912")).putNull("col1").put("col2", "x".repeat(400))
                .put("col3", new java.math.BigDecimal("1E+900")).put("col4", 9007199254740993L);
        row.putObject("col5").put("a", 1);
        data.put("changelog", "retract");
        JsonNode model = model("kex_sql_query", result, LIMITS);
        JsonNode cells = model.get("rows").get(0);

        assertThat(cells.get("c0").asText()).isEqualTo("12345678901234567.8912");
        assertThat(cells.get("c1").asText()).isEqualTo("NULL");
        assertThat(cells.get("c2").asText()).hasSize(301).endsWith("…");
        assertThat(cells.get("c3").asText()).isEqualTo("1E+900");
        assertThat(cells.get("c4").asText()).isEqualTo("9007199254740993");
        assertThat(cells.get("c5").asText()).isEqualTo("{\"a\":1}");
        assertThat(cells.get("c6").isNull()).as("colonne absente de la ligne").isTrue();
        assertThat(model.get("note").asText()).contains("2 colonnes de plus", "journal");

        data.putArray("rows");
        data.putArray("columns").add("id");
        data.remove("changelog");
        assertThat(model("kex_sql_query", result, LIMITS).get("note").asText()).isEqualTo("La requête n'a rendu aucune ligne.");
    }

    @Test
    void les_passages_gardent_leur_source_et_disent_quand_ils_sont_coupes() throws IOException {
        JsonNode model = model("spectra_search", fixture("spectra_search"), LIMITS);
        assertThat(model.get("passages").get(0).get("href").asText()).isEqualTo("https://docs.example/runbook-facturation");
        assertThat(model.get("passages").get(1).get("href").isNull()).isTrue();
        assertThat(model.get("passages").get(1).get("excerpt").asText()).endsWith("…");
        assertThat(model.get("scope").asText()).contains("pas forcément");

        JsonNode asked = model("spectra_ask", JSON.readTree("{\"answer\":\"a\",\"sources\":[]}"), LIMITS);
        assertThat(asked.get("passagesNote").asText()).isEqualTo("Aucun passage trouvé dans cette collection.");
        assertThat(asked.get("scope").asText()).isEmpty();
    }

    @Test
    void les_durees_de_tranche_se_lisent() {
        assertThat(ExplorerViews.duration(86_400_000)).isEqualTo("1 j");
        assertThat(ExplorerViews.duration(7_200_000)).isEqualTo("2 h");
        assertThat(ExplorerViews.duration(75_000)).isEqualTo("75 s");
        assertThat(ExplorerViews.duration(250)).isEqualTo("250 ms");
    }
}
