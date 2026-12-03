// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HypothesisEngineTest {

    static final Instant T = Instant.parse("2026-12-03T08:12:00Z");
    static final String WINDOW = "2026-12-03T07:50:00Z/2026-12-03T08:15:00Z";
    final HypothesisEngine engine = new HypothesisEngine(0.85);

    static ToolObservation observed(String id, String tool, String source) {
        return new ToolObservation(id, tool, source, ToolEnvelope.Status.SUCCESS, T, true, false, "EXHAUSTED");
    }

    static Evidence cite(String id, String tool) {
        return new Evidence(id, null, tool, null, "observé");
    }

    static Hypothesis hypothesis(String id, List<Evidence> support, List<Evidence> refuting, List<String> missing) {
        return new Hypothesis(id, "énoncé " + id, HypothesisStatus.PROPOSED, null, WINDOW, support, refuting, List.of(),
                missing);
    }

    final List<ToolObservation> ledger = List.of(
            observed("EV-001", "db.get_active_locks", "pg-orders-prod"),
            observed("EV-002", "obs.query_metrics", "prometheus"),
            observed("EV-003", "k8s.get_workload_health", "kubernetes"),
            observed("EV-004", "obs.search_logs", "prometheus"));

    @Test
    void deux_sources_distinctes_et_une_rivale_refutee_confirment_au_dessus_du_seuil() {
        var assessments = engine.assess(List.of(
                hypothesis("HYP-DB", List.of(cite("EV-001", "db.get_active_locks"), cite("EV-002", "obs.query_metrics")),
                        List.of(), List.of()),
                hypothesis("HYP-DEPLOY", List.of(), List.of(cite("EV-003", "k8s.get_workload_health")), List.of())),
                ledger);

        assertThat(assessments.get(0).hypothesis().status()).isEqualTo(HypothesisStatus.CONFIRMED);
        assertThat(assessments.get(0).hypothesis().confidenceScore()).isEqualTo(0.90);
        assertThat(assessments.get(0).blockers()).isEmpty();
        assertThat(assessments.get(1).hypothesis().status()).isEqualTo(HypothesisStatus.REFUTED);
        assertThat(assessments.get(1).hypothesis().confidenceScore()).isZero();
    }

    @Test
    void une_seule_source_reste_sous_le_seuil_quel_que_soit_le_nombre_de_preuves() {
        var assessments = engine.assess(List.of(
                hypothesis("H1", List.of(cite("EV-002", "obs.query_metrics"), cite("EV-004", "obs.search_logs")),
                        List.of(), List.of()),
                hypothesis("H2", List.of(), List.of(cite("EV-003", "k8s.get_workload_health")), List.of())), ledger);

        Hypothesis h1 = assessments.get(0).hypothesis();
        assertThat(h1.status()).isEqualTo(HypothesisStatus.SUPPORTED);
        assertThat(h1.confidenceScore()).isLessThan(0.85);
        assertThat(assessments.get(0).blockers()).anyMatch(b -> b.contains("deux sources"));
    }

    @Test
    void sans_rivale_refutee_le_score_est_plafonne_sous_le_seuil() {
        var assessments = engine.assess(List.of(
                hypothesis("H1", List.of(cite("EV-001", "db.get_active_locks"), cite("EV-002", "obs.query_metrics"),
                        cite("EV-003", "k8s.get_workload_health"), cite("EV-004", "obs.search_logs")), List.of(), List.of()),
                hypothesis("H2", List.of(), List.of(), List.of())), ledger);

        assertThat(assessments.get(0).hypothesis().status()).isEqualTo(HypothesisStatus.SUPPORTED);
        assertThat(assessments.get(0).hypothesis().confidenceScore()).isEqualTo(0.8499);
        assertThat(assessments.get(0).blockers()).anyMatch(b -> b.contains("concurrente"));
        assertThat(assessments.get(1).hypothesis().status()).isEqualTo(HypothesisStatus.PROPOSED);
        assertThat(assessments.get(1).hypothesis().confidenceScore()).isZero();
    }

    @Test
    void un_controle_bloquant_en_attente_interdit_de_conclure_un_controle_ordinaire_non() {
        List<Evidence> support = List.of(cite("EV-001", "db.get_active_locks"), cite("EV-002", "obs.query_metrics"));
        Hypothesis rival = hypothesis("H2", List.of(), List.of(cite("EV-003", "k8s.get_workload_health")), List.of());

        var blocked = engine.assess(List.of(hypothesis("H1", support, List.of(), List.of("[BLOQUANT] lire pg_locks")), rival),
                ledger);
        var ordinary = engine.assess(List.of(hypothesis("H1", support, List.of(), List.of("vérifier le pool")), rival), ledger);

        assertThat(blocked.get(0).hypothesis().status()).isEqualTo(HypothesisStatus.SUPPORTED);
        assertThat(blocked.get(0).blockers()).anyMatch(b -> b.contains("lire pg_locks"));
        assertThat(ordinary.get(0).hypothesis().status()).isEqualTo(HypothesisStatus.CONFIRMED);
    }

    @Test
    void une_preuve_inventee_en_echec_non_mesuree_documentaire_ou_mal_attribuee_ne_pese_rien() {
        List<ToolObservation> weak = List.of(
                new ToolObservation("EV-010", "db.get_active_locks", "pg", ToolEnvelope.Status.ERROR, T, true, false, null),
                new ToolObservation("EV-011", "obs.query_metrics", "prom", ToolEnvelope.Status.SUCCESS, T, false, false, null),
                new ToolObservation("EV-012", "memory.get_validated_runbook", "kex-memory", ToolEnvelope.Status.SUCCESS, T,
                        true, true, null),
                observed("EV-013", "obs.search_logs", "loki"));
        var assessments = engine.assess(List.of(
                hypothesis("H1", List.of(cite("EV-010", "db.get_active_locks"), cite("EV-011", "obs.query_metrics"),
                        cite("EV-012", "memory.get_validated_runbook"), cite("EV-013", "db.get_active_locks"),
                        cite("EV-999", "obs.query_metrics"), new Evidence(null, null, "x", null, "sans id")), List.of(), List.of()),
                hypothesis("H2", List.of(), List.of(cite("EV-010", "db.get_active_locks")), List.of())), weak);

        assertThat(assessments.get(0).hypothesis().status()).isEqualTo(HypothesisStatus.PROPOSED);
        assertThat(assessments.get(0).hypothesis().confidenceScore()).isZero();
        // Une réfutation qui ne renvoie à rien de comptable ne réfute pas.
        assertThat(assessments.get(1).hypothesis().status()).isEqualTo(HypothesisStatus.PROPOSED);
    }

    @Test
    void une_preuve_hors_fenetre_ou_une_fenetre_illisible_ne_comptent_pas() {
        List<ToolObservation> late = List.of(
                new ToolObservation("EV-001", "db.get_active_locks", "pg", ToolEnvelope.Status.SUCCESS,
                        Instant.parse("2026-12-03T09:00:00Z"), true, false, null),
                observed("EV-002", "obs.query_metrics", "prometheus"));
        List<Evidence> support = List.of(cite("EV-001", "db.get_active_locks"), cite("EV-002", "obs.query_metrics"));

        var outside = engine.assess(List.of(hypothesis("H1", support, List.of(), List.of()),
                hypothesis("H2", List.of(), List.of(), List.of())), late);
        var unreadable = engine.assess(List.of(new Hypothesis("H1", "e", HypothesisStatus.PROPOSED, null, "hier/demain",
                support, List.of(), List.of(), List.of()), hypothesis("H2", List.of(), List.of(), List.of())), ledger);
        var noWindow = engine.assess(List.of(new Hypothesis("H1", "e", HypothesisStatus.PROPOSED, null, null,
                support, List.of(), List.of(), List.of()), hypothesis("H2", List.of(), List.of(), List.of())), late);

        assertThat(outside.get(0).hypothesis().confidenceScore()).isEqualTo(0.40);
        assertThat(unreadable.get(0).hypothesis().confidenceScore()).isZero();
        assertThat(noWindow.get(0).hypothesis().confidenceScore()).isEqualTo(0.80);
        assertThat(HypothesisEngine.window("2026-12-03T09:00:00Z/2026-12-03T08:00:00Z")).isEmpty();
        assertThat(HypothesisEngine.window("une/deux/trois")).isEmpty();
    }

    @Test
    void le_score_ecrit_par_le_modele_est_ignore_et_les_noms_dOutils_sont_compares_sans_separateur() {
        Hypothesis claimed = new Hypothesis("H1", "le modèle est sûr de lui", HypothesisStatus.SUPPORTED, 0.99, WINDOW,
                List.of(cite("EV-001", "dbget_active_locks")), List.of(), List.of(), List.of());

        var assessments = engine.assess(List.of(claimed, hypothesis("H2", List.of(), List.of(), List.of())), ledger);

        assertThat(assessments.get(0).hypothesis().confidenceScore()).isEqualTo(0.40);
        assertThat(assessments.get(0).hypothesis().status()).isEqualTo(HypothesisStatus.SUPPORTED);
    }

    @Test
    void a_lepuisement_seules_les_hypotheses_ouvertes_deviennent_inconclusives() {
        Hypothesis open = hypothesis("H1", List.of(), List.of(), List.of());
        Hypothesis refuted = new Hypothesis("H2", "e", HypothesisStatus.REFUTED, 0.0, null, List.of(),
                List.of(cite("EV-003", "k8s.get_workload_health")), List.of(), List.of());

        assertThat(HypothesisEngine.inconclusive(open).status()).isEqualTo(HypothesisStatus.INCONCLUSIVE);
        assertThat(HypothesisEngine.inconclusive(refuted)).isSameAs(refuted);
    }

    @Test
    void le_seuil_est_borne() {
        assertThatThrownBy(() -> new HypothesisEngine(0.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HypothesisEngine(1.5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HypothesisEngine(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new HypothesisEngine(1.0).threshold()).isEqualTo(1.0);
    }
}
