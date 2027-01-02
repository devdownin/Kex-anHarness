// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.TokenBudgetService;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ArchitectDiffAlertServiceTest {

    private static final ArchitectMissionProperties MISSION_PROPS =
            new ArchitectMissionProperties(true, "myarchitec", "REASONING", 2, 100, Duration.ofMillis(1));

    @Test
    void declenche_les_alertes_sur_regression_cat_baisse_score_rupture_surface_et_derive_ontologie() {
        ArchitectDiffAlertService service = new ArchitectDiffAlertService(
                mock(McpToolCatalog.class), MISSION_PROPS, ArchitectDiffAlertProperties.defaults(), null);

        List<ArchitectDiffAlertService.DiffAlert> alerts = service.evaluateRules(Map.of(
                "baseline_cat_verdict", "GO CAT",
                "current_cat_verdict", "NO-GO CAT",
                "score_delta", -7.5,
                "endpoints_removed", 2,
                "topics_removed", 1,
                "concept_drifts_new", 1));

        assertThat(alerts).extracting(ArchitectDiffAlertService.DiffAlert::code)
                .containsExactly("CAT_REGRESSION", "SCORE_REGRESSION", "CONTRACT_BREAK", "CONCEPT_DRIFT");
    }

    @Test
    void aucune_alerte_quand_l_architecture_progresse_sans_rupture_ni_derive() {
        ArchitectDiffAlertService service = new ArchitectDiffAlertService(
                mock(McpToolCatalog.class), MISSION_PROPS, ArchitectDiffAlertProperties.defaults(), null);

        List<ArchitectDiffAlertService.DiffAlert> alerts = service.evaluateRules(Map.of(
                "baseline_cat_verdict", "NO-GO CAT",
                "current_cat_verdict", "GO SOUS RÉSERVE CAT",
                "score_delta", 11.1,
                "endpoints_removed", 0,
                "topics_removed", 0,
                "concept_drifts_new", 0));

        assertThat(alerts).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void la_fin_d_une_seconde_mission_execute_arch_diff_et_joint_les_alertes_au_compte_rendu() {
        McpToolCatalog tools = mock(McpToolCatalog.class);
        when(tools.callGoverned(eq("myarchitec"), eq("start_mission"), any())).thenAnswer(call -> {
            Map<String, Object> args = call.getArgument(2);
            return new McpToolResult("myarchitec", "start_mission", false, List.of(),
                    Map.of("status", "running", "output_dir", args.get("output_dir")));
        });
        when(tools.callGoverned(eq("myarchitec"), eq("next_mission_step"), any()))
                .thenReturn(new McpToolResult("myarchitec", "next_mission_step", false, List.of(),
                        Map.of("status", "done", "stopped", "", "progress", Map.of("reading", "10/10"))));
        when(tools.call(eq("myarchitec"), eq("diff_architecture_runs"), any()))
                .thenReturn(new McpToolResult("myarchitec", "diff_architecture_runs", false, List.of(),
                        Map.of("summary", Map.of(
                                "baseline_cat_verdict", "GO CAT",
                                "current_cat_verdict", "GO SOUS RÉSERVE CAT",
                                "score_delta", -6.0,
                                "endpoints_removed", 0,
                                "topics_removed", 0,
                                "concept_drifts_new", 1))));

        ArchitectDiffAlertService alertService = new ArchitectDiffAlertService(
                tools, MISSION_PROPS, ArchitectDiffAlertProperties.defaults(), null);
        ArchitectMissionService missions = new ArchitectMissionService(
                mock(AgentService.class), tools, mock(TokenBudgetService.class),
                MISSION_PROPS, () -> "modele", Runnable::run, Clock.systemUTC(), alertService);

        ArchitectMission first = missions.start("equipe", "Alice",
                new ArchitectMission.Request("/repo/peage", "/out/v1", null, "quick", 1.0));
        assertThat(first.progress()).doesNotContainKey("arch_diff_alerts");

        ArchitectMission second = missions.start("equipe", "Alice",
                new ArchitectMission.Request("/repo/peage", "/out/v2", null, "quick", 1.0));
        assertThat(second.progress()).containsKeys("arch_diff_summary", "arch_diff_alerts");
        List<ArchitectDiffAlertService.DiffAlert> attached =
                (List<ArchitectDiffAlertService.DiffAlert>) second.progress().get("arch_diff_alerts");
        assertThat(attached).extracting(ArchitectDiffAlertService.DiffAlert::code)
                .containsExactly("CAT_REGRESSION", "SCORE_REGRESSION", "CONCEPT_DRIFT");
    }
}
