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
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Les vues des outils MyArchitec. Les jeux de test sont de vrais résultats de ses outils, lancés sur
 * le dépôt de Kafka SQL Explorer puis réduits ; seuls les chemins ont été ramenés à ceux de l'image
 * ({@code /audit-output}, {@code /target}).
 */
class MyArchitecPresentersTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final A2uiProperties LIMITS = new A2uiProperties(true, 50, 5, Duration.ofMinutes(30));
    private static final AuditReportLinks LINKS =
            new AuditReportLinks(new AuditReportProperties("http://localhost:8090/reports/", "/audit-output"));

    static Stream<SurfacePresenter> presenters() {
        return Stream.of(new AuditQualityPresenter(), new AuditComparisonPresenter(), new AuditReportPresenter(LINKS),
                new AuditBootstrapPresenter(LINKS), new DependencyGraphPresenter(), new DebtHotspotsPresenter(),
                new ArchitectureMapPresenter(LINKS), new ReviewSheetPresenter(LINKS), new KafkaFlowPresenter(LINKS),
                new AuditSummaryPresenter(), new ReviewQueuePresenter(), new DossierPresenter(LINKS),
                new LandscapePresenter(LINKS), new DossierConsistencyPresenter(),
                new ArchDiffPresenter(LINKS), new OntologyPresenter());
    }

    /** Chaque outil avec son présentateur : un présentateur peut en servir plusieurs. */
    static Stream<Arguments> toolViews() {
        return presenters().flatMap(presenter -> presenter.tools().stream().sorted()
                .map(tool -> Arguments.of(tool, presenter)));
    }

    static JsonNode fixture(String tool) throws IOException {
        try (InputStream in = MyArchitecPresentersTest.class.getResourceAsStream("/a2ui/myarchitec/" + tool + ".json")) {
            return JSON.readTree(in);
        }
    }

    private static JsonNode model(SurfacePresenter presenter, JsonNode result) {
        return JSON.valueToTree(presenter.present(result, LIMITS).orElseThrow().dataModel());
    }

    @Test
    void la_synthese_garde_le_non_verifiable_a_part_et_dit_le_score_indicatif() throws IOException {
        JsonNode model = model(new AuditQualityPresenter(), fixture("validate_audit_results"));

        assertThat(model.get("scoreLabel").asText()).isEqualTo("Maturité (indicative)");
        assertThat(model.get("score")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":50.0}"));
        assertThat(model.get("notVerifiable")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":82.9}"));
        assertThat(model.get("compliance").get(3).get("status").asText()).startsWith("Non vérifiable");
        assertThat(model.get("compliance").get(3).get("count").get("value").asInt()).isEqualTo(29);
        assertThat(model.get("complianceNote").asText()).isEqualTo(
                "6 exigence(s) évaluable(s) sur 35 : le score ne porte que sur celles-là.");
        // Les réserves de l'outil passent avant les chiffres : « score non significatif ».
        assertThat(model.get("reserves").asText()).contains("score de maturité non significatif");
        assertThat(model.get("severities").get(1)).isEqualTo(JSON.readTree(
                "{\"severity\":\"high\",\"tone\":\"danger\",\"count\":{\"measured\":true,\"value\":2}}"));
        assertThat(model.get("errorsNote").asText()).startsWith("Aucune erreur bloquante");
    }

    @Test
    void une_synthese_sans_compte_ne_devient_pas_zero() throws IOException {
        ObjectNode result = (ObjectNode) fixture("validate_audit_results");
        ObjectNode summary = (ObjectNode) result.get("recalculated_summary");
        ((ObjectNode) summary.get("findings_by_severity")).remove("critical");
        summary.remove("not_verifiable_rate");
        ((ObjectNode) summary.get("overall_maturity")).remove("is_indicative");
        result.put("valid", false);
        result.putArray("errors").add("STD-004 : preuve introuvable");

        JsonNode model = model(new AuditQualityPresenter(), result);
        assertThat(model.get("severities").get(0).get("count").get("measured").asBoolean()).isFalse();
        assertThat(model.get("notVerifiable").get("measured").asBoolean()).isFalse();
        // Sans le drapeau, le score est dit indicatif : le doute ne profite pas au chiffre.
        assertThat(model.get("scoreLabel").asText()).isEqualTo("Maturité (indicative)");
        assertThat(model.get("verdictTone").asText()).isEqualTo("danger");
        assertThat(model.get("errors").get(0).get("message").asText()).isEqualTo("STD-004 : preuve introuvable");
    }

    @Test
    void la_comparaison_liste_les_nouveaux_constats_d_abord_et_garde_les_ecarts_de_l_outil() throws IOException {
        JsonNode model = model(new AuditComparisonPresenter(), fixture("compare_audits"));

        JsonNode findings = model.get("findings");
        assertThat(findings.get(0).get("state").asText()).isEqualTo("Nouveau");
        assertThat(findings.get(0).get("id").asText()).isEqualTo("F-AUTO-009");
        assertThat(findings.get(0).get("severityTone").asText()).isEqualTo("danger");
        assertThat(findings.get(findings.size() - 1).get("state").asText()).isEqualTo("Résolu");
        assertThat(model.get("findingsSummary").asText())
                .isEqualTo("Constats — Nouveau : 1 · Persistant : 7 · Dérogé ou contesté : 0 · Résolu : 1.");
        assertThat(model.get("scoreDelta")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":0.0}"));
        assertThat(model.get("versions").asText()).isEqualTo(
                "De l'audit du 2026-12-08 (commit c3e3d4ba06e9) à l'audit du 2026-12-15 (commit 9b1e0c7d2a4f).");
        assertThat(model.get("requirements").get(0)).isEqualTo(JSON.readTree(
                "{\"change\":\"Régressée\",\"id\":\"STD-005\",\"before\":\"partially_compliant\",\"after\":\"non_compliant\"}"));
        assertThat(model.get("requirementsNote").asText()).startsWith("33 exigence(s) inchangée(s)");
    }

    @Test
    void deux_audits_non_comparables_le_disent_avec_les_raisons_de_l_outil() throws IOException {
        ObjectNode result = (ObjectNode) fixture("compare_audits");
        result.put("comparable", false);
        result.putArray("comparability_warnings").add("référentiels différents (v1.1 / v1.2)");

        JsonNode model = model(new AuditComparisonPresenter(), result);
        assertThat(model.get("comparable").asText()).isEqualTo("NON comparables");
        assertThat(model.get("comparableTone").asText()).isEqualTo("danger");
        assertThat(model.get("reserves").asText())
                .isEqualTo("Pourquoi ces audits ne se comparent pas : référentiels différents (v1.1 / v1.2).");
    }

    @Test
    void les_livrables_s_ouvrent_par_la_route_reports_portail_en_tete() throws IOException {
        JsonNode model = model(new AuditReportPresenter(LINKS), fixture("generate_audit_report"));

        assertThat(model.get("files").get(0)).isEqualTo(JSON.readTree("{\"label\":\"Portail de l'audit (HTML)\","
                + "\"file\":\"audit-dashboard.html\",\"href\":\"http://localhost:8090/reports/audit-dashboard.html\","
                + "\"access\":\"ouvrir\"}"));
        assertThat(model.get("files").get(1).get("label").asText()).isEqualTo("Rapport Word");
        assertThat(model.get("charts").get(0).get("href").asText())
                .isEqualTo("http://localhost:8090/reports/evidence/charts/maturity-gauge.png");
        assertThat(model.get("qa").asText()).isEqualTo("QA conforme");
    }

    @Test
    void sans_adresse_configuree_un_livrable_est_nomme_sans_lien() throws IOException {
        AuditReportLinks none = new AuditReportLinks(new AuditReportProperties("", "/audit-output"));
        JsonNode model = model(new AuditReportPresenter(none), fixture("generate_audit_report"));

        assertThat(model.get("files").get(0).get("href").isNull()).isTrue();
        assertThat(model.get("files").get(0).get("access").asText()).startsWith("lien non configuré");
        assertThat(model.get("access").asText()).contains("kex.ui.a2ui.audit-reports.upstream-url");
    }

    @Test
    void le_pre_audit_dit_ses_limites_avant_les_tableaux_et_ne_mesure_pas_une_couverture_absente() throws IOException {
        JsonNode model = model(new AuditBootstrapPresenter(LINKS), fixture("bootstrap_audit"));

        assertThat(model.get("reserves").asText()).startsWith("Limites de la collecte : Contrôles dynamiques")
                .contains("Clone Git superficiel");
        assertThat(model.get("candidates")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":8}"));
        JsonNode hotspot = model.get("hotspots").get(0);
        assertThat(hotspot.get("path").asText()).endsWith("FlinkSqlService.java");
        assertThat(hotspot.get("coverage").get("measured").asBoolean()).isFalse();
        JsonNode cycle = model.get("cycles").get(0);
        assertThat(cycle.get("root").asText()).isEqualTo("com.compagnonsdudev.kafkasqlexplorer");
        assertThat(cycle.get("members").asText()).startsWith("(racine) · config · domain");
        assertThat(model.get("files").get(0).get("href").asText())
                .isEqualTo("http://localhost:8090/reports/audit-results.json");
    }

    @Test
    void le_graphe_de_dependances_compte_ses_cycles_et_dit_un_graphe_absent() throws IOException {
        DependencyGraphPresenter presenter = new DependencyGraphPresenter();
        JsonNode model = model(presenter, fixture("dependency_graph"));

        assertThat(model.get("verdict").asText()).isEqualTo("1 cycle");
        assertThat(model.get("graphs").get(1).get("edges").get("value").asInt()).isEqualTo(82);
        assertThat(model.get("hubs").get(1)).isEqualTo(JSON.readTree("{\"graph\":\"Paquets\",\"node\":\"com.compagnonsdudev.kafkasqlexplorer.mcp\",\"fanIn\":9,\"fanOut\":12,\"instability\":0.571}"));

        ObjectNode partial = (ObjectNode) fixture("dependency_graph");
        partial.remove("module_graph");
        JsonNode missing = model(presenter, partial).get("graphs").get(0);
        assertThat(missing.get("cycles").get("measured").asBoolean()).isFalse();
    }

    @Test
    void les_points_chauds_disent_la_couverture_non_mesuree_et_le_couplage() throws IOException {
        JsonNode model = model(new DebtHotspotsPresenter(), fixture("analyze_debt_hotspots"));

        assertThat(model.get("coverage")).isEqualTo(JSON.readTree("{\"measured\":false,"
                + "\"reason\":\"aucun rapport de couverture (JaCoCo, Cobertura) trouvé dans le dépôt\"}"));
        assertThat(model.get("scored").get("value").asInt()).isEqualTo(582);
        assertThat(model.get("hotspots")).hasSize(8);
        assertThat(model.get("couplings").get(0).get("scope").asText()).isEqualTo("même paquet");
    }

    @Test
    void la_cartographie_resume_les_interfaces_et_ouvre_les_diagrammes() throws IOException {
        JsonNode model = model(new ArchitectureMapPresenter(LINKS), fixture("architecture_map"));

        assertThat(model.get("style").asText()).isEqualTo("Style observé : Service/application web en couches.");
        assertThat(model.get("infrastructure").get(0).get("name").asText()).isEqualTo("Kafka");
        assertThat(model.get("interfaces").findValuesAsText("kind")).contains("Contrôleur REST", "Producteur Kafka");
        assertThat(model.get("leaksNote").asText()).startsWith("Aucune fuite");
        assertThat(model.get("diagrams").get(0).get("href").asText())
                .isEqualTo("http://localhost:8090/reports/evidence/diagrams/context.mmd");
        assertThat(model.get("flows").get(0).get("where").asText()).endsWith("AssistantController.java:39");
    }

    @Test
    void la_fiche_de_revue_s_ouvre_d_un_lien_et_ne_se_tranche_pas_ici() throws IOException {
        ReviewSheetPresenter presenter = new ReviewSheetPresenter(LINKS);
        JsonNode model = model(presenter, fixture("export_review_sheet"));

        assertThat(model.get("findings")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":8}"));
        assertThat(model.get("files").get(0).get("href").asText())
                .isEqualTo("http://localhost:8090/reports/human-review.yml");
        assertThat(model.get("how").asText()).contains("apply_human_review").contains("un humain l'approuve");
        // Aucun bouton : ni valider, ni contester, ni réexporter (l'export écraserait une revue en cours).
        assertThat(presenter.present(fixture("export_review_sheet"), LIMITS).orElseThrow().components())
                .noneMatch(component -> "Button".equals(component.get("component")));
        assertThat(presenter.actions(ReviewSheetPresenter.TOOL, null, Map.of("source_path", "/target"))).isEmpty();
    }

    @Test
    void en_mode_relais_la_vue_dit_que_le_lien_passe_par_kex_et_expire() throws IOException {
        AuditReportProperties relay = new AuditReportProperties("", "/audit-output", "http://myarchitec:8090/reports/",
                "jeton", java.time.Duration.ofMinutes(30), "cle", null, null);
        JsonNode model = model(new ReviewSheetPresenter(new AuditReportLinks(relay)), fixture("export_review_sheet"));

        assertThat(model.get("access").asText()).contains("passent par Argos Supervisor").contains("30 min");
        assertThat(model.get("files").get(0).get("href").asText()).startsWith(AuditReportLinks.RELAY_PATH);
    }

    @Test
    void seules_les_vues_en_lecture_proposent_de_rafraichir() throws IOException {
        Map<String, Object> arguments = Map.of("source_path", "/target");
        assertThat(new AuditQualityPresenter().actions("validate_audit_results", null, arguments)).isEmpty();
        assertThat(new AuditReportPresenter(LINKS).actions("generate_audit_report", null, arguments)).isEmpty();
        assertThat(new AuditBootstrapPresenter(LINKS).actions("bootstrap_audit", null, arguments)).isEmpty();
        assertThat(new DependencyGraphPresenter().actions("dependency_graph", null, arguments))
                .extracting(SurfaceAction::name).containsExactly(SurfaceAction.REFRESH);
        assertThat(new DependencyGraphPresenter().actions("dependency_graph", null, null)).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("presenters")
    void une_erreur_de_l_outil_ou_un_resultat_d_une_autre_forme_n_a_pas_de_vue(SurfacePresenter presenter)
            throws IOException {
        assertThat(presenter.present(JSON.readTree(
                "{\"error\":{\"code\":\"SOURCE_NOT_FOUND\",\"message\":\"introuvable\",\"details\":{}}}"), LIMITS)).isEmpty();
        assertThat(presenter.present(null, LIMITS)).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("toolViews")
    void la_vue_respecte_le_protocole_et_les_catalogues(String tool, SurfacePresenter presenter) throws IOException {
        A2uiConformance.check(presenter.present(fixture(tool), LIMITS).orElseThrow().components());
    }

    @Test
    void les_flux_kafka_d_explorer_nomment_ses_topics_internes_et_sa_base() throws IOException {
        JsonNode model = model(new KafkaFlowPresenter(LINKS), fixture("kafka_flow_graph"));

        assertThat(model.get("verdict").asText()).isEqualTo("relevé partiel");
        assertThat(model.get("services")).hasSize(1);
        JsonNode explorer = model.get("services").get(0);
        assertThat(explorer.get("produces").asText()).contains("internal.audit.history", "internal.mcp.audit");
        assertThat(explorer.get("database").asText()).isEqualTo("JDBC (pilote PostgreSQL)");
        // 13 appels sans nom de topic, et 2 groupes calculés (préfixe + usage) que MyArchitec ne devine pas.
        assertThat(explorer.get("unresolved")).isEqualTo(JSON.readTree("{\"measured\":true,\"value\":15}"));
        assertThat(explorer.get("groups").asText()).isEqualTo("non lu");
        assertThat(model.get("unresolved")).hasSize(15);
        assertThat(model.get("unresolved").findValuesAsText("reason"))
                .contains("identifiant de groupe « transientGroup(purpose) » non résolu");
        assertThat(model.get("unresolved").findValuesAsText("reason")).contains("« topicName » non résolu");
        assertThat(model.get("coverage").asText()).contains("ne prouve ni l'absence", "13 appel(s) Kafka sans nom", "2 groupe(s) de consommateurs");
        assertThat(model.get("diagrams").findValuesAsText("file")).contains("evidence/diagrams/kafka-flow.png", "evidence/diagrams/kafka-flow.mmd");
    }

    @Test
    void un_service_sans_indice_n_est_pas_sans_base_et_un_compte_absent_n_est_pas_zero() throws IOException {
        ObjectNode shop = (ObjectNode) fixture("kafka_flow_graph_shop");
        ((ObjectNode) shop.get("services").get(0)).remove("unresolved");
        JsonNode model = model(new KafkaFlowPresenter(LINKS), shop);

        Map<String, JsonNode> byName = new java.util.HashMap<>();
        model.get("services").forEach(row -> byName.put(row.get("service").asText(), row));
        assertThat(byName.get("notifier").get("database").asText()).isEqualTo("aucun accès lu");
        assertThat(byName.get("orders").get("database").asText()).isEqualTo("PostgreSQL / JPA");
        assertThat(byName.get("billing").get("consumes").asText()).isEqualTo("orders.created");
        assertThat(model.get("services").get(0).get("unresolved").get("measured").asBoolean()).isFalse();
        assertThat(model.get("topics").findValuesAsText("note")).anyMatch(note -> note.startsWith("seulement configuré"));
    }

    @Test
    void la_cartographie_reprend_les_flux_kafka_quand_l_outil_les_rend() throws IOException {
        ObjectNode map = (ObjectNode) fixture("architecture_map");
        var presenter = new ArchitectureMapPresenter(LINKS);
        assertThat(model(presenter, map).has("kafka")).isFalse();

        map.set("kafka_flow", fixture("kafka_flow_graph_shop"));
        var view = presenter.present(map, LIMITS).orElseThrow();
        JsonNode model = JSON.valueToTree(view.dataModel());
        assertThat(model.get("kafka")).hasSize(3);
        assertThat(model.get("kafkaNote").asText()).contains("2 appel(s) Kafka sans nom");
        assertThat(JSON.valueToTree(view.components()).findValuesAsText("id")).contains("kafka");
    }

    @Test
    void le_pre_audit_complet_ouvre_ses_documents_et_dit_qu_ils_precedent_l_evaluation() throws IOException {
        JsonNode model = model(new AuditBootstrapPresenter(LINKS), fixture("run_pre_audit"));

        assertThat(model.get("files").findValuesAsText("label")).startsWith("Portail de l'audit (HTML)", "Rapport Word")
                .contains("Fiche de revue (YAML)", "Architecture technique (Word)");
        assertThat(model.get("next").asText()).startsWith("Documents écrits avant toute évaluation").contains("get_review_queue");
        assertThat(model(new AuditBootstrapPresenter(LINKS), fixture("bootstrap_audit")).get("next").asText())
                .contains("generate_audit_report");
    }

    @Test
    void le_pdf_demande_s_ouvre_depuis_la_vue_sous_un_nom_lisible() throws IOException {
        ObjectNode audit = (ObjectNode) fixture("run_pre_audit");
        ((ObjectNode) audit.get("files")).put("pdf", "/audit-output/audit.pdf");
        assertThat(model(new AuditBootstrapPresenter(LINKS), audit).get("files").findValuesAsText("label"))
                .contains("Rapport PDF");

        ObjectNode dossier = (ObjectNode) fixture("build_project_dossier");
        ((ObjectNode) dossier.at("/audit/generated_files")).put("pdf", "/audit-output/audit.pdf");
        assertThat(model(new DossierPresenter(LINKS), dossier).get("files").findValuesAsText("label"))
                .contains("Audit — Document PDF");
    }

    @Test
    void un_score_non_significatif_ne_montre_pas_son_chiffre() throws IOException {
        ObjectNode result = (ObjectNode) fixture("get_audit_summary");
        assertThat(result.at("/overall_maturity/score_0_100").asDouble()).isEqualTo(61.8);

        JsonNode model = model(new AuditSummaryPresenter(), result);
        assertThat(model.get("score")).isEqualTo(JSON.readTree(
                "{\"measured\":false,\"reason\":\"Score non significatif (couverture 23 %)\"}"));
        assertThat(model.get("verdictTone").asText()).isEqualTo("unknown");
        assertThat(model.get("risks").get(0).get("origin").asText()).isEqualTo("proposé par l'outil");

        result.put("score", "72.0");
        assertThat(model(new AuditSummaryPresenter(), result).at("/score/value").asDouble()).isEqualTo(61.8);
    }

    @Test
    void le_verdict_go_ne_se_confond_ni_avec_no_go_ni_avec_non_statuable() {
        assertThat(AuditSummaryPresenter.verdictTone("GO CAT")).isEqualTo("ok");
        assertThat(AuditSummaryPresenter.verdictTone("GO SOUS RÉSERVE CAT")).isEqualTo("warning");
        assertThat(AuditSummaryPresenter.verdictTone("NO-GO CAT")).isEqualTo("danger");
        assertThat(AuditSummaryPresenter.verdictTone("NON STATUABLE CAT")).isEqualTo("unknown");
        assertThat(AuditSummaryPresenter.verdictTone("autre")).isEqualTo("unknown");
        assertThat(AuditSummaryPresenter.verdictTone(null)).isEqualTo("unknown");
    }

    @Test
    void la_file_d_instruction_dit_sa_page_et_ne_se_tranche_pas_ici() throws IOException {
        ReviewQueuePresenter presenter = new ReviewQueuePresenter();
        ObjectNode result = (ObjectNode) fixture("get_review_queue");
        JsonNode model = model(presenter, result);

        assertThat(model.get("items").get(0).get("id").asText()).isEqualTo("STD-020");
        assertThat(model.get("items").get(0).get("blocking").asText()).isEqualTo("oui");
        assertThat(model.get("items").get(0).get("status").asText()).isEqualTo("non vérifiable");
        assertThat(model.get("itemsNote").asText()).isEqualTo("6 élément(s) affiché(s) sur 40.");
        assertThat(presenter.actions(ReviewQueuePresenter.TOOL, result, Map.of("audit_results_path", "/audit-output/a.json")))
                .extracting(SurfaceAction::name).containsExactly(SurfaceAction.REFRESH);

        ObjectNode finding = JSON.createObjectNode().put("kind", "finding").put("id", "F-AUTO-001").put("done", true);
        result.putArray("items").add(finding);
        ((ObjectNode) result.get("summary")).put("queue_total", 1);
        JsonNode row = model(presenter, result).get("items").get(0);
        assertThat(row.get("status").asText()).isEqualTo("constat automatique");
        assertThat(row.get("review").asText()).isEqualTo("tranché");
    }

    @Test
    void un_dossier_genere_dit_son_etat_avant_ses_fichiers() throws IOException {
        DossierPresenter presenter = new DossierPresenter(LINKS);

        JsonNode dex = model(presenter, fixture("generate_dex"));
        assertThat(dex.get("status").asText()).isEqualTo("Non conforme");
        assertThat(dex.get("statusTone").asText()).isEqualTo("warning");
        assertThat(dex.get("todo")).hasSize(12);
        assertThat(dex.get("files").get(0).get("href").asText()).isEqualTo("http://localhost:8090/reports/dex/dex.html");

        JsonNode daa = model(presenter, fixture("generate_daa"));
        assertThat(daa.get("status").asText()).isEqualTo("6 question(s) ouverte(s)");
        JsonNode dat = model(presenter, fixture("generate_dat"));
        assertThat(dat.get("status").asText()).isEqualTo("à relire");
        assertThat(dat.get("todo").get(0).get("item").asText()).startsWith("Confirmer l'identifiant composant");

        JsonNode unified = model(presenter, fixture("build_project_dossier"));
        assertThat(unified.get("facts").asText()).contains("3 non faits faute de matière");
        assertThat(unified.get("files").findValuesAsText("label")).startsWith("Sommaire du dossier", "Audit — Page HTML");
        assertThat(presenter.actions(DossierPresenter.DEX, null, Map.of("source_path", "/target"))).isEmpty();
        assertThat(presenter.present(JSON.readTree("{\"generated_files\":{},\"summary\":{}}"), LIMITS)).isEmpty();
    }

    @Test
    void les_vues_transverses_disent_le_releve_partiel_avant_les_constats() throws IOException {
        LandscapePresenter presenter = new LandscapePresenter(LINKS);
        JsonNode kafka = model(presenter, fixture("kafka_landscape"));

        assertThat(kafka.get("coverage").asText()).endsWith("Relevé partiel dans : orders.");
        assertThat(kafka.get("findings").get(0).get("code").asText()).isEqualTo("KL-GROUP-SHARED-TOPIC");
        assertThat(kafka.get("findings").get(0).get("tone").asText()).isEqualTo("danger");
        assertThat(kafka.get("flows").findValuesAsText("consumers")).contains("billing (billing), shipping (billing)");

        JsonNode system = model(presenter, fixture("system_landscape"));
        assertThat(system.get("flows").findValuesAsText("kind")).contains("Kafka", "base partagée");
        assertThat(system.get("files").get(1).get("label").asText()).isEqualTo("Document Word");
        assertThat(presenter.actions(LandscapePresenter.KAFKA, null, Map.of("sources", List.of("/target"))))
                .extracting(SurfaceAction::tool).containsExactly(LandscapePresenter.KAFKA);
    }

    @Test
    void un_controle_non_fait_n_est_pas_un_controle_reussi() throws IOException {
        DossierConsistencyPresenter presenter = new DossierConsistencyPresenter();
        ObjectNode result = (ObjectNode) fixture("validate_dossier_consistency");
        assertThat(model(presenter, result).get("verdictTone").asText()).isEqualTo("ok");

        result.get("checks").forEach(check -> ((ObjectNode) check).put("status", "skipped"));
        JsonNode nothing = model(presenter, result);
        assertThat(nothing.get("verdict").asText()).isEqualTo("rien n'a été contrôlé");
        assertThat(nothing.get("verdictTone").asText()).isEqualTo("unknown");

        result.put("valid", false).putArray("errors").add("Versions différentes : audit 3be767b, DAT 1a2b3c4");
        JsonNode failed = model(presenter, result);
        assertThat(failed.get("verdictTone").asText()).isEqualTo("danger");
        assertThat(failed.get("issues").get(0).get("message").asText()).startsWith("Versions différentes");
    }

    /** Les vues que dessine {@code src/test/browser/a2ui.mjs}, figées ; {@code -Da2ui.regenerate=true} les réécrit. */
    @ParameterizedTest
    @MethodSource("toolViews")
    void la_vue_figee_pour_la_console_est_celle_que_le_presentateur_produit(String tool, SurfacePresenter presenter)
            throws IOException {
        var view = presenter.present(fixture(tool), LIMITS).orElseThrow();
        JsonNode actual = JSON.valueToTree(Map.of("components", view.components(), "dataModel", view.dataModel()));
        Path file = Path.of("src/test/resources/a2ui/myarchitec/" + tool + ".view.json");
        if (Boolean.getBoolean("a2ui.regenerate")) {
            Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(actual) + "\n");
        }
        assertThat(JSON.readTree(Files.readString(file))).isEqualTo(actual);
    }

    @Test
    void la_vue_arch_diff_affiche_verdict_delta_mermaid_et_lien_relais() throws IOException {
        ArchDiffPresenter presenter = new ArchDiffPresenter(LINKS);
        var view = presenter.present(fixture("diff_architecture_runs"), LIMITS).orElseThrow();
        JsonNode model = JSON.valueToTree(view.dataModel());

        assertThat(model.get("verdictTransition").asText()).isEqualTo("NO-GO CAT → GO SOUS RÉSERVE CAT");
        assertThat(model.get("verdictTone").asText()).isEqualTo("warning");
        assertThat(model.get("scoreDeltaBadge").asText()).isEqualTo("+11.1 pts");
        assertThat(model.get("scoreDeltaTone").asText()).isEqualTo("ok");
        assertThat(model.get("mermaid").asText()).contains("classDef added");
        assertThat(model.get("files").get(0).get("href").asText())
                .isEqualTo("http://localhost:8090/reports/v1.1/arch-diff.html");
        assertThat(presenter.actions(ArchDiffPresenter.TOOL, null, Map.of("baseline_dir", "/a", "current_dir", "/b")))
                .extracting(SurfaceAction::name).containsExactly(SurfaceAction.REFRESH);
    }

    @Test
    void la_vue_ontologie_affiche_concepts_derives_et_paires_ambigues_sans_auto_validation() throws IOException {
        OntologyPresenter presenter = new OntologyPresenter();
        JsonNode model = model(presenter, fixture("align_polyglot_concepts"));

        assertThat(model.get("status").asText()).contains("SL-CONCEPT-DRIFT");
        assertThat(model.get("concepts").get(0).get("scope").asText()).isEqualTo("Polyglotte");
        assertThat(model.get("drifts").get(0).get("code").asText()).isEqualTo("SL-CONCEPT-DRIFT");
        assertThat(model.get("ambiguous").get(0).get("pairId").asText()).isEqualTo("AMB-001");
        assertThat(model.get("ambiguous").get(0).get("proposal").asText()).isEqualTo("SAME_CONCEPT (proposed)");
        assertThat(model.get("ambiguousNote").asText()).contains("domain_synonyms.yml").contains("jamais auto-validé");
        // record_ontology_arbitrations écrit : jamais de bouton Rafraîchir.
        assertThat(presenter.actions(OntologyPresenter.RECORD, null, Map.of("landscape_path", "/l.json"))).isEmpty();
        assertThat(presenter.actions(OntologyPresenter.ALIGN, null, Map.of("sources", List.of("/a"))))
                .extracting(SurfaceAction::name).containsExactly(SurfaceAction.REFRESH);
    }

    @Test
    void le_paysage_systeme_affiche_l_ontologie_quand_elle_est_presente() throws IOException {
        ObjectNode system = (ObjectNode) fixture("system_landscape");
        system.set("domain_ontology", fixture("align_polyglot_concepts").get("domain_ontology"));
        var view = new LandscapePresenter(LINKS).present(system, LIMITS).orElseThrow();
        JsonNode model = JSON.valueToTree(view.dataModel());
        assertThat(model.get("ontology")).hasSize(2);
        assertThat(model.get("ontologyNote").asText()).contains("SL-CONCEPT-DRIFT");
        assertThat(JSON.valueToTree(view.components()).findValuesAsText("id")).contains("ontology");
    }

    @Test
    void chaque_outil_n_a_qu_un_presentateur() {
        List<String> tools = presenters().flatMap(presenter -> presenter.tools().stream()).toList();
        assertThat(tools).doesNotHaveDuplicates().hasSize(22);
    }
}
