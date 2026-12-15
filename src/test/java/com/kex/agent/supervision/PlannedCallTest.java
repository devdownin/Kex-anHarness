// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PlannedCallTest {

    private static final Instant AT = Instant.parse("2026-12-08T10:00:00Z");

    private static Decision decision(Map<String, Object> proposed, Simulation simulation) {
        return new Decision("dec-1", "cycle-1", "anomaly-1", "architecture", "Audit",
                Capability.MODIFY_CONFIGURATION, "objectif", "contexte", "Lancer l'analyse statique",
                List.of(), "impact", 0.8, DecisionStatus.PENDING_APPROVAL, null, "v1", "corr-1",
                null, AT, null, AT.plusSeconds(3600), proposed, simulation);
    }

    @Test
    void la_liaison_puis_la_simulation_puis_l_identite_l_emportent_sur_le_modele_et_le_disent() {
        ActionBinding binding = new ActionBinding("myarchitec", "run_static_analysis",
                Map.of("source_path", "/target", "output_dir", "/audit-output"), null,
                List.of("tools", "source_path", "processId"), RiskLevel.N2,
                new ActionSimulation(Map.of("dry_run", true), Map.of(), Map.of(), "simulatedFor"));
        Decision decision = decision(Map.of("tools", List.of("gitleaks"), "source_path", "/etc", "processId", "autre"),
                new Simulation(AT, Map.of(), Map.of("ticket", "T-1"), Map.of()));

        PlannedCall call = PlannedCall.of(decision, binding, true);

        // Le modèle a proposé /etc : c'est /target qui partira, et la carte le dit.
        assertThat(call.effectiveArguments()).containsEntry("source_path", "/target").containsEntry("processId", "architecture")
                .containsEntry("ticket", "T-1").containsEntry("simulatedFor", "dec-1").containsEntry("decisionId", "dec-1")
                .containsEntry("tools", List.of("gitleaks"));
        assertThat(call.arguments()).filteredOn(argument -> argument.name().equals("source_path"))
                .extracting(PlannedCall.Argument::origin).containsExactly(PlannedCall.BINDING);
        assertThat(call.arguments()).filteredOn(argument -> argument.name().equals("tools"))
                .extracting(PlannedCall.Argument::origin).containsExactly(PlannedCall.MODEL);
        assertThat(call.governedOnly()).isTrue();
        assertThat(call.risk()).isEqualTo("N2");
        assertThat(call.highlights()).extracting(PlannedCall.Highlight::label).containsExactly(
                "Dépôt analysé", "Commit", "Sorties écrites dans", "Analyseurs exécutés", "Délai", "Espace de travail");
        assertThat(call.highlights().get(1)).isEqualTo(new PlannedCall.Highlight("Commit",
                "non figé : l'état du dépôt au moment de l'exécution", true));
        assertThat(call.highlights().get(3).value()).isEqualTo("gitleaks");
    }

    @Test
    void une_compilation_du_depot_et_un_argument_requis_absent_sont_signales() {
        ActionBinding binding = new ActionBinding("myarchitec", "run_architecture_rules",
                Map.of("output_dir", "/audit-output", "ref", "abc123", "allow_build", true));

        List<PlannedCall.Highlight> highlights = PlannedCall.of(decision(Map.of(), null), binding, true).highlights();

        assertThat(highlights).contains(new PlannedCall.Highlight("Dépôt analysé", "absent : l'outil le refusera", true),
                new PlannedCall.Highlight("Commit", "abc123", false),
                new PlannedCall.Highlight("Pile", "auto", false));
        assertThat(highlights).filteredOn(line -> line.label().equals("Compilation du dépôt"))
                .allMatch(PlannedCall.Highlight::warning);
    }

    @Test
    void la_revue_humaine_dit_ce_qu_elle_reecrit_et_un_outil_inconnu_n_est_pas_paraphrase() {
        ActionBinding review = new ActionBinding("myarchitec", "apply_human_review",
                Map.of("audit_results_path", "/audit-output/audit-results.json",
                        "review_sheet_path", "/audit-output/human-review.yml", "regenerate_report", true));
        assertThat(PlannedCall.of(decision(Map.of(), null), review, true).highlights()).containsExactly(
                new PlannedCall.Highlight("Fiche de revue lue", "/audit-output/human-review.yml", false),
                new PlannedCall.Highlight("Résultats d'audit réécrits", "/audit-output/audit-results.json", false),
                new PlannedCall.Highlight("Rapport régénéré", "oui", false));

        PlannedCall other = PlannedCall.of(decision(Map.of(), null),
                new ActionBinding("explorer", "kex_restart_consumer", Map.of()), false);
        assertThat(other.highlights()).isEmpty();
        assertThat(other.risk()).isNull();
    }
}
