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
 * {@code kex_sql_query} ont été relevés sur Argos Explorer 2.33.1 devant un vrai broker, comme ceux de
 * l'impact d'un consommateur, des changements, des déploiements, des deux périodes et du dossier
 * d'incident ; ceux des métriques, des seuils prédits et des passages sont écrits d'après les types que ces serveurs sérialisent.
 */
class ExplorerPresentersTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final A2uiProperties LIMITS = new A2uiProperties(true, 50, 5, Duration.ofMinutes(30));
    private static final A2uiProperties TIGHT = new A2uiProperties(true, 1, 1, Duration.ofMinutes(30));
    private static final ExplorerLinks LINKS = new ExplorerLinks(new ExplorerUiProperties("https://explorer.example/"));
    private static final List<SurfacePresenter> PRESENTERS = List.of(new TopicActivityPresenter(LINKS),
            new MetricSeriesPresenter(), new ClusterHealthPresenter(), new ConsumerDiagnosisPresenter(),
            new ProcessHealthPresenter(), new SqlResultPresenter(), new KnowledgePassagesPresenter(),
            new ConsumerImpactPresenter(), new RecentChangesPresenter(LINKS), new DeploymentEventsPresenter(),
            new WindowsComparisonPresenter(LINKS), new PredictedBreachesPresenter());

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
            "kex_diagnose_consumer", "kex_process_health", "kex_sql_query",
            "kex_consumer_lag_trend", "kex_catch_up_estimate", "kex_consumer_progress",
            "kex_pending_business_keys", "kex_recent_changes", "kex_deployment_events",
            "kex_compare_windows", "kex_list_predicted_threshold_breaches", "kex_incident_evidence", "spectra_search"})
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
            "kex_diagnose_consumer", "kex_process_health", "kex_sql_query",
            "kex_consumer_lag_trend", "kex_catch_up_estimate", "kex_consumer_progress",
            "kex_pending_business_keys", "kex_recent_changes", "kex_deployment_events",
            "kex_compare_windows", "kex_list_predicted_threshold_breaches", "kex_incident_evidence"})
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
    void la_tendance_du_retard_ne_conclut_pas_sans_deux_releves() throws IOException {
        ObjectNode result = fixture("kex_consumer_lag_trend");
        ObjectNode change = (ObjectNode) result.at("/data/lagChange");
        assertThat(model("kex_consumer_lag_trend", result, LIMITS).get("explanation").asText()).isEqualTo("Le retard est stable.");
        change.put("value", 12);
        assertThat(model("kex_consumer_lag_trend", result, LIMITS).get("explanation").asText()).isEqualTo("Le retard augmente.");
        change.put("value", -12);
        assertThat(model("kex_consumer_lag_trend", result, LIMITS).get("explanation").asText()).isEqualTo("Le retard diminue.");
        change.putNull("value").put("measured", false).put("reason", "two complete readings required");
        JsonNode first = model("kex_consumer_lag_trend", result, LIMITS);
        assertThat(first.get("explanation").asText()).contains("non mesurée");
        assertThat(first.at("/change/reason").asText()).isEqualTo("two complete readings required");
    }

    @Test
    void un_rattrapage_estime_a_une_date_et_se_dit_une_projection() throws IOException {
        ObjectNode result = fixture("kex_catch_up_estimate");
        JsonNode blocked = model("kex_catch_up_estimate", result, LIMITS);
        assertThat(blocked.get("tone").asText()).isEqualTo("warning");
        assertThat(blocked.get("verdict").asText()).isEqualTo("NE RATTRAPE PAS");
        assertThat(blocked.at("/catchUpAt/measured").asBoolean()).isFalse();
        assertThat(blocked.at("/catchUpAt/reason").asText()).contains("does not exceed production");

        ObjectNode data = (ObjectNode) result.get("data");
        data.put("verdict", "CATCHING_UP").putArray("partitionsUnmeasured").add(1).add(2);
        ((ObjectNode) data.get("estimatedCatchUpAt")).put("measured", true).put("value", "2026-12-29T16:00:00Z").putNull("reason");
        JsonNode model = model("kex_catch_up_estimate", result, LIMITS);
        assertThat(model.get("tone").asText()).isEqualTo("ok");
        assertThat(model.at("/catchUpAt/value").asLong()).isEqualTo(1798560000000L);
        assertThat(model.get("facts").asText()).contains("pas une promesse", "2 partitions non mesurées");

        ((ObjectNode) data.get("estimatedCatchUpAt")).put("value", "bientôt");
        assertThat(model("kex_catch_up_estimate", result, LIMITS).at("/catchUpAt/reason").asText()).contains("date illisible");
    }

    @Test
    void un_groupe_sans_rien_a_lire_n_est_pas_en_panne() throws IOException {
        ObjectNode result = fixture("kex_consumer_progress");
        assertThat(model("kex_consumer_progress", result, LIMITS).get("facts").asText())
                .isEqualTo("2 partitions avancées · 1 partition bloquée");
        for (Map.Entry<String, String> expected : Map.of("IDLE", "info", "STALLED", "danger", "UNKNOWN", "unknown").entrySet()) {
            ((ObjectNode) result.get("data")).put("verdict", expected.getKey());
            assertThat(model("kex_consumer_progress", result, LIMITS).get("tone").asText()).isEqualTo(expected.getValue());
        }
    }

    @Test
    void un_comptage_interrompu_d_objets_metier_se_dit_un_minimum() throws IOException {
        ObjectNode result = fixture("kex_pending_business_keys");
        assertThat(model("kex_pending_business_keys", result, LIMITS).get("verdict").asText()).isEqualTo("COMPTAGE COMPLET");
        ((ObjectNode) result.get("data")).put("exhaustive", false).put("keysUnreadable", 1).putNull("keyField");
        var view = presenter("kex_pending_business_keys").present(result, LIMITS).orElseThrow();
        JsonNode model = JSON.valueToTree(view.dataModel());
        assertThat(model.get("verdict").asText()).isEqualTo("AU MOINS");
        assertThat(model.get("explanation").asText()).contains("minimum");
        assertThat(view.components()).anyMatch(component -> "Objets distincts, au moins".equals(component.get("label")));
        assertThat(model.get("facts").asText()).contains("clé Kafka du message", "1 message sans clé lisible");
    }

    @Test
    void sans_changement_releve_la_vue_dit_si_c_est_une_preuve() throws IOException {
        ObjectNode result = fixture("kex_recent_changes");
        JsonNode change = model("kex_recent_changes", result, LIMITS).get("changes").get(0);
        assertThat(change.get("kind").asText()).isEqualTo("Configuration");
        assertThat(change.get("href").asText()).isEqualTo("https://explorer.example/topic/orders.validated");
        assertThat(change.at("/observedAfter/value").asLong()).isLessThan(change.at("/observedBy/value").asLong());

        ((ObjectNode) result.get("data")).putArray("changes");
        assertThat(model("kex_recent_changes", result, LIMITS).get("changesNote").asText()).contains("pas une preuve");
        ((ObjectNode) result.get("coverage")).put("stopReason", "EXHAUSTED");
        assertThat(model("kex_recent_changes", result, LIMITS).get("changesNote").asText()).isEqualTo("Aucun changement relevé.");
    }

    @Test
    void des_deploiements_sans_source_sont_inconnus_pas_absents() throws IOException {
        ObjectNode result = fixture("kex_deployment_events");
        ObjectNode data = (ObjectNode) result.get("data");
        ((ObjectNode) data.get("events").get(2)).put("timeSource", "RECORD");
        data.put("recordsUnreadable", 2);
        JsonNode model = model("kex_deployment_events", result, LIMITS);
        assertThat(model.get("events").get(0).get("version").asText()).as("le plus récent d'abord").isEqualTo("3.5.0");
        assertThat(model.get("events").get(0).get("note").asText()).isEqualTo("Daté par sa publication dans Kafka.");
        assertThat(model.get("events").get(1).get("tone").asText()).isEqualTo("danger");
        assertThat(model.get("facts").asText()).isEqualTo("2 événements illisibles");
        assertThat(model("kex_deployment_events", result, TIGHT).get("eventsNote").asText()).startsWith("2 déploiements non affichés");

        data.putArray("events");
        assertThat(model("kex_deployment_events", result, LIMITS).get("eventsNote").asText()).isEqualTo("Aucun déploiement sur la période.");
        ((ObjectNode) result.get("coverage")).put("stopReason", "LIMIT");
        assertThat(model("kex_deployment_events", result, LIMITS).get("eventsNote").asText()).contains("pas une preuve");
        data.put("status", "NOT_CONFIGURED").putNull("source");
        JsonNode unknown = model("kex_deployment_events", result, LIMITS);
        assertThat(unknown.get("eventsNote").asText()).contains("inconnus, pas absents");
        assertThat(unknown.get("tone").asText()).isEqualTo("unknown");
    }

    @Test
    void une_periode_non_mesuree_garde_sa_raison() throws IOException {
        ObjectNode result = fixture("kex_compare_windows");
        ObjectNode topic = (ObjectNode) result.at("/data/topics/0");
        topic.put("activityTrend", "UNKNOWN");
        ((ObjectNode) topic.get("recent")).putNull("value").put("measured", false).put("reason", "topic was not reached");
        JsonNode row = model("kex_compare_windows", result, LIMITS).get("topics").get(0);
        assertThat(row.at("/previous/value").asLong()).isEqualTo(300);
        assertThat(row.at("/recent/reason").asText()).isEqualTo("topic was not reached");
        assertThat(row.at("/silent/measured").asBoolean()).isFalse();
        assertThat(row.get("trend").asText()).isEqualTo("Non mesuré");
        assertThat(model("kex_compare_windows", result, LIMITS).at("/topics/2/change/value").asDouble()).isEqualTo(135.7);
        ((ObjectNode) result.get("data")).putArray("stages");
        assertThat(presenter("kex_compare_windows").present(result, LIMITS).orElseThrow().components())
                .noneMatch(component -> "stages".equals(component.get("id")));
    }

    @Test
    void les_seuils_franchis_passent_devant_et_un_releve_partiel_ne_rassure_pas() throws IOException {
        ObjectNode result = fixture("kex_list_predicted_threshold_breaches");
        JsonNode model = model("kex_list_predicted_threshold_breaches", result, LIMITS);
        assertThat(model.get("verdict").asText()).isEqualTo("1 FRANCHISSEMENT PRÉVU");
        assertThat(model.get("series").findValuesAsText("outcome"))
                .containsExactly("Franchissement prévu", "Non évalué", "Pas de franchissement", "Sans seuil");
        assertThat(model.at("/series/1/bound/reason").asText()).contains("LAST_VALUE");

        ArrayNode series = (ArrayNode) result.get("data");
        ((ObjectNode) series.get(0).at("/breach/threshold")).put("visibility", "SHADOW");
        series.remove(1);
        JsonNode partial = model("kex_list_predicted_threshold_breaches", result, LIMITS);
        assertThat(partial.get("verdict").asText()).isEqualTo("INCOMPLET");
        assertThat(partial.at("/series/1/note").asText()).contains("mode observation");
        ((ObjectNode) result.get("coverage")).put("stopReason", "EXHAUSTED").putArray("topicsNotReached");
        assertThat(model("kex_list_predicted_threshold_breaches", result, LIMITS).get("verdict").asText()).isEqualTo("AUCUN PRÉVU");
        series.removeAll();
        assertThat(model("kex_list_predicted_threshold_breaches", result, LIMITS).get("seriesNote").asText()).isEqualTo("Aucune série à évaluer.");
    }

    @Test
    void un_dossier_d_incident_reprend_la_sante_du_processus() throws IOException {
        var view = presenter("kex_incident_evidence").present(fixture("kex_incident_evidence"), LIMITS).orElseThrow();
        assertThat(view.components()).anyMatch(component -> "Dossier d'incident".equals(component.get("text")));
        JsonNode model = JSON.valueToTree(view.dataModel());
        assertThat(model.get("subject").asText()).isEqualTo("commandes");
        assertThat(model.get("charts")).hasSize(2);
        assertThat(model.get("consumers").get(0).get("groupId").asText()).isEqualTo("billing");
    }

    @Test
    void les_durees_de_tranche_se_lisent() {
        assertThat(ExplorerViews.duration(86_400_000)).isEqualTo("1 j");
        assertThat(ExplorerViews.duration(7_200_000)).isEqualTo("2 h");
        assertThat(ExplorerViews.duration(75_000)).isEqualTo("75 s");
        assertThat(ExplorerViews.duration(250)).isEqualTo("250 ms");
    }
}
