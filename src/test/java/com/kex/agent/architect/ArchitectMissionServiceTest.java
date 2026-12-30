// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.Executor;

import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStructuredAnswer;
import com.kex.agent.agent.AgentUsage;
import com.kex.agent.agent.StructuredOutputException;
import com.kex.agent.agent.TokenBudgetService;
import com.kex.agent.architect.ArchitectMission.Status;
import com.kex.agent.config.RoutingDecision;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ArchitectMissionServiceTest {

    private static final ArchitectMission.Request REQUEST = new ArchitectMission.Request("/target", "/out", null, "quick", 2.0);
    private static final Map<String, Object> ANALYZE = Map.of("status", "running", "step_id", "a1", "phase_label", "Analyse du dépôt",
            "title", "Analyse du dépôt", "needs_model", false, "progress", Map.of());
    private static final Map<String, Object> READ = Map.of("status", "running", "step_id", "r1", "phase_label", "Lecture du code",
            "title", "OrderController", "needs_model", true, "prompt", "Explique", "answer_schema", Map.of("type", "object"),
            "progress", Map.of("reading", "3/39"));
    private static final Map<String, Object> DONE = Map.of("status", "done", "stopped", "", "progress", Map.of("reading", "39/39"));

    private final AgentService agent = mock(AgentService.class);
    private final TokenBudgetService budgets = mock(TokenBudgetService.class);
    private final McpToolCatalog tools = mock(McpToolCatalog.class);
    /** Ce que joue Argos Architect : les étapes à rendre, et ce que l'agent lui a soumis. */
    private final Deque<Map<String, Object>> steps = new ArrayDeque<>();
    private final Deque<Map<String, Object>> receipts = new ArrayDeque<>();
    private final List<Map<String, Object>> submitted = new ArrayList<>();

    @BeforeEach
    void architect() {
        when(tools.callGoverned(eq("myarchitec"), anyString(), any())).thenAnswer(call -> switch (call.<String>getArgument(1)) {
            case "start_mission" -> ok(Map.of("status", "running", "output_dir", "/srv/out"));
            case "next_mission_step" -> ok(steps.size() > 1 ? steps.poll() : steps.peek());
            default -> {
                submitted.add(call.getArgument(2));
                yield ok(receipts.isEmpty() ? Map.of("status", "running") : receipts.poll());
            }
        });
    }

    private static McpToolResult ok(Map<String, Object> body) {
        return new McpToolResult("myarchitec", "outil", false, List.of(), body);
    }

    private ArchitectMissionService service(Executor executor, int maxSteps) {
        return new ArchitectMissionService(agent, tools, budgets,
                new ArchitectMissionProperties(true, "myarchitec", "REASONING", 1, maxSteps, Duration.ofMillis(1)), () -> "modele-par-defaut", executor, Clock.systemUTC());
    }

    private void modelAnswers(AgentUsage usage, String model) {
        when(agent.askStructuredOnce(anyString(), anyString(), any(), anyString(), any())).thenReturn(new AgentStructuredAnswer("c", Map.of("notes", List.of()),
                List.of(), usage, "stop", List.of(), new RoutingDecision("REASONING", "REASONING", "e", "p", model, false, List.of(), "")));
    }

    @Test
    void deroule_la_mission_et_rend_chaque_reponse_avec_ce_qu_elle_a_coute() {
        steps.addAll(List.of(ANALYZE, READ, DONE));
        receipts.addAll(List.of(Map.of("status", "working"), Map.of("status", "running"), Map.of("status", "running")));
        modelAnswers(new AgentUsage(1000, 50), "claude-x");
        when(budgets.cost(1000, 50)).thenReturn(12_500L);

        ArchitectMission mission = service(Runnable::run, 100).start("equipe", "Alice", REQUEST);

        assertThat(mission.status()).isEqualTo(Status.DONE);
        assertThat(mission.progress()).containsEntry("reading", "39/39");
        assertThat(mission.actor()).isEqualTo("Alice");
        // L'analyse rendue deux fois : la première, Argos Architect travaillait encore.
        assertThat(submitted).hasSize(3).allSatisfy(s -> assertThat(s).containsEntry("output_dir", "/srv/out"));
        assertThat(submitted.get(0)).doesNotContainKeys("answer", "usage");
        assertThat(submitted.get(2)).containsEntry("step_id", "r1").containsEntry("answer", Map.of("notes", List.of()))
                .containsEntry("usage", Map.of("model", "claude-x", "input_tokens", 1000, "output_tokens", 50, "cost_usd", 0.0125, "finish_reason", "stop"));
        verify(agent).askStructuredOnce("equipe", "Explique", Map.of("type", "object"), "REASONING", Set.of());
    }

    @Test
    void une_contre_verification_demande_un_autre_modele_que_l_auteur_des_risques() {
        Map<String, Object> challenge = new java.util.HashMap<>(READ);
        challenge.put("avoid_models", List.of("claude-x"));
        steps.addAll(List.of(challenge, DONE));
        modelAnswers(new AgentUsage(1000, 50), "autre");

        service(Runnable::run, 100).start("equipe", "Alice", REQUEST);

        verify(agent).askStructuredOnce("equipe", "Explique", Map.of("type", "object"), "REASONING", Set.of("claude-x"));
        assertThat(submitted.getFirst().get("usage")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP).containsEntry("model", "autre");
    }

    @Test
    void un_cout_sans_tarif_configure_est_tu_et_non_nul() {
        steps.addAll(List.of(READ, DONE));
        modelAnswers(new AgentUsage(1000, null), null);
        when(budgets.cost(anyLong(), anyLong())).thenReturn(0L);

        service(Runnable::run, 100).start("equipe", "Alice", REQUEST);

        assertThat(submitted.getFirst()).containsEntry("usage", Map.of("input_tokens", 1000, "finish_reason", "stop"));
    }

    @Test
    void sans_routage_le_modele_du_deploiement_est_nomme() {
        steps.addAll(List.of(READ, DONE));
        when(agent.askStructuredOnce(anyString(), anyString(), any(), anyString(), any()))
                .thenReturn(new AgentStructuredAnswer("c", Map.of("notes", List.of()), List.of(), null, "stop"));

        service(Runnable::run, 100).start("equipe", "Alice", REQUEST);

        assertThat(submitted.getFirst()).containsEntry("usage", Map.of("model", "modele-par-defaut", "finish_reason", "stop"));
    }

    @Test
    void une_reponse_coupee_puis_decoupee_n_arrete_pas_la_mission() {
        for (int i = 0; i < 4; i++) {
            steps.add(READ);
            receipts.add(Map.of("status", "running", "split", true));
        }
        steps.add(DONE);
        when(agent.askStructuredOnce(anyString(), anyString(), any(), anyString(), any())).thenAnswer(call -> {
            StructuredOutputException cut = mock(StructuredOutputException.class);
            when(cut.getMessage()).thenReturn("JSON illisible");
            when(cut.usage()).thenReturn(new AgentUsage(3000, 4096));
            when(cut.finishReason()).thenReturn("max_tokens");
            return throwing(cut);
        });

        ArchitectMission mission = service(Runnable::run, 100).start("equipe", "Alice", REQUEST);

        assertThat(mission.status()).isEqualTo(Status.DONE);
        assertThat(submitted).hasSize(4).allSatisfy(s -> assertThat(s).containsEntry("error", "JSON illisible")
                .containsEntry("usage", Map.of("model", "modele-par-defaut", "input_tokens", 3000, "output_tokens", 4096, "finish_reason", "max_tokens")));
    }

    private static AgentStructuredAnswer throwing(RuntimeException failure) {
        throw failure;
    }

    @Test
    void trois_pannes_du_modele_de_suite_arretent_la_mission() {
        steps.add(READ);
        when(agent.askStructuredOnce(anyString(), anyString(), any(), anyString(), any())).thenThrow(new IllegalStateException("clé refusée"));

        ArchitectMission mission = service(Runnable::run, 100).start("equipe", "Alice", REQUEST);

        assertThat(mission.status()).isEqualTo(Status.FAILED);
        assertThat(mission.message()).contains("clé refusée").contains("relancer reprend ici");
        assertThat(submitted).hasSize(3).allSatisfy(s -> assertThat(s).containsEntry("error", "clé refusée").doesNotContainKey("answer"));
    }

    @Test
    void un_refus_d_argos_architect_se_dit_au_lancement() {
        when(tools.callGoverned(any(), eq("start_mission"), any())).thenReturn(new McpToolResult("myarchitec", "start_mission", false,
                List.of("{\"error\":{\"code\":\"INVALID_INPUT\",\"message\":\"`ai: false`\"}}"), null));
        ArchitectMissionService service = service(Runnable::run, 100);

        assertThatThrownBy(() -> service.start("equipe", "Alice", REQUEST)).isInstanceOf(IllegalArgumentException.class).hasMessage("`ai: false`");
        assertThat(service.list("equipe")).isEmpty();
        verify(agent, never()).askStructuredOnce(any(), any(), any(), any(), any());
    }

    @Test
    void une_mission_a_la_fois_par_dossier_et_dans_la_limite() {
        List<Runnable> waiting = new ArrayList<>();
        steps.addAll(List.of(READ, DONE));
        modelAnswers(null, "x");
        ArchitectMissionService service = service(waiting::add, 100);
        service.start("equipe", "Alice", REQUEST);

        assertThatThrownBy(() -> service.start("autre", "Bob", REQUEST)).isInstanceOf(IllegalStateException.class).hasMessageContaining("ce dossier");
        assertThatThrownBy(() -> service.start("equipe", "Alice", new ArchitectMission.Request("/b", "/out-b", null, null, null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("en cours");
        waiting.getFirst().run();
        assertThat(service.start("equipe", "Alice", REQUEST).status()).isEqualTo(Status.RUNNING);
        assertThat(service.list("equipe")).hasSize(2);
    }

    @Test
    void un_arret_demande_attend_la_fin_de_l_etape_et_reste_dans_l_equipe() {
        List<Runnable> waiting = new ArrayList<>();
        steps.add(READ);
        modelAnswers(null, "x");
        ArchitectMissionService service = service(waiting::add, 100);
        String id = service.start("equipe", "Alice", REQUEST).id();

        assertThatThrownBy(() -> service.stop("autre", id)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.get("autre", id)).isInstanceOf(NoSuchElementException.class);
        assertThat(service.list("autre")).isEmpty();
        service.stop("equipe", id);
        waiting.getFirst().run();

        assertThat(service.get("equipe", id).status()).isEqualTo(Status.STOPPED);
        verify(agent, never()).askStructuredOnce(any(), any(), any(), any(), any());
    }

    @Test
    void une_mission_qui_n_avance_pas_s_arrete() {
        steps.add(READ);
        modelAnswers(null, "x");

        ArchitectMission mission = service(Runnable::run, 4).start("equipe", "Alice", REQUEST);

        assertThat(mission.status()).isEqualTo(Status.STOPPED);
        assertThat(mission.message()).contains("4 étapes");
        verify(agent, times(4)).askStructuredOnce(any(), any(), any(), any(), any());
    }

    @Test
    void un_serveur_muet_est_un_echec_et_le_budget_atteint_se_dit() {
        steps.add(Map.of("status", "done", "stopped", "budget"));
        assertThat(service(Runnable::run, 9).start("equipe", "Alice", REQUEST).message()).contains("Budget atteint");

        when(tools.callGoverned(any(), eq("next_mission_step"), any())).thenReturn(new McpToolResult("myarchitec", "x", true, List.of("injoignable"), null));
        ArchitectMission lost = service(Runnable::run, 9).start("equipe", "Alice", REQUEST);
        assertThat(lost.status()).isEqualTo(Status.FAILED);
        assertThat(lost.message()).contains("injoignable");
    }
}
