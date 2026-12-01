// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.kex.agent.agent.AgentExecution;
import com.kex.agent.agent.AgentTimeoutException;
import com.kex.agent.agent.ToolCallRecorder;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class ModelFailuresTest {

    private static com.openai.errors.OpenAIServiceException openai(int status) {
        return switch (status) {
            case 400 -> com.openai.errors.BadRequestException.builder()
                    .headers(com.openai.core.http.Headers.builder().build()).build();
            default -> com.openai.errors.UnexpectedStatusCodeException.builder().statusCode(status)
                    .headers(com.openai.core.http.Headers.builder().build()).build();
        };
    }

    /** Le registre de production, pas un registre monté pour le test : c'est là que le défaut vivait. */
    private static CircuitBreakerRegistry productionRegistry() {
        return new ResilienceConfig().circuitBreakerRegistry(new ResilienceProperties(10, 5, 50f,
                Duration.ofSeconds(30), 3, 3, Duration.ofMillis(500)), new SimpleMeterRegistry());
    }

    @Test
    void classe_les_echecs_selon_ce_qu_ils_disent_du_fournisseur() {
        assertThat(ModelFailures.requestSpecific(openai(400))).isTrue();
        assertThat(ModelFailures.requestSpecific(new RuntimeException(openai(422)))).isTrue();
        assertThat(ModelFailures.requestSpecific(openai(503))).isFalse();

        assertThat(ModelFailures.unbilled(new RuntimeException(new ConnectException("refused")))).isTrue();
        assertThat(ModelFailures.unbilled(openai(429))).isTrue();
        assertThat(ModelFailures.unbilled(openai(400))).isTrue();
        assertThat(ModelFailures.unbilled(openai(503))).isTrue();
        // Ambigus : la génération a pu avoir lieu, la réservation reste.
        assertThat(ModelFailures.unbilled(openai(500))).isFalse();
        assertThat(ModelFailures.unbilled(openai(408))).isFalse();
        assertThat(ModelFailures.unbilled(new SocketTimeoutException())).isFalse();
        assertThat(ModelFailures.unbilled(new IllegalStateException())).isFalse();

        assertThat(ModelFailures.notAProviderOutage(new AgentTimeoutException(Duration.ofSeconds(1), "c", true))).isTrue();
        assertThat(ModelFailures.notAProviderOutage(new AgentTimeoutException(Duration.ofSeconds(1), "c", false))).isFalse();
    }

    @Test
    void la_configuration_agent_model_est_enregistree_sous_son_nom() {
        // RoutingChatModel la relit par ce nom : absente, ses disjoncteurs comptaient toute exception.
        assertThat(productionRegistry().getConfiguration("agent-model")).isPresent();
    }

    @Test
    void le_disjoncteur_du_modele_ignore_une_requete_refusee_et_un_plafond_tombe_pendant_un_outil() {
        CircuitBreaker breaker = productionRegistry().circuitBreaker("agent-model");
        for (int i = 0; i < 10; i++) {
            breaker.onError(1, TimeUnit.MILLISECONDS, openai(400));
            breaker.onError(1, TimeUnit.MILLISECONDS, new AgentTimeoutException(Duration.ofSeconds(1), "c", true));
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();

        for (int i = 0; i < 5; i++) breaker.onError(1, TimeUnit.MILLISECONDS, openai(503));
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void une_destination_ne_s_ouvre_pas_sur_des_requetes_refusees_mais_sur_une_panne() {
        ChatModel refusing = mock(ChatModel.class);
        given(refusing.call(any(Prompt.class))).willThrow(openai(400));
        ChatModel down = mock(ChatModel.class);
        given(down.call(any(Prompt.class))).willThrow(new RuntimeException(new ConnectException("refused")));
        var endpoint = new LlmRoutingProperties.Endpoint(LlmRoutingProperties.Provider.VLLM,
                "http://localhost:8000/v1", null, "m", Duration.ofSeconds(30), 2048, 0.2);
        var props = new LlmRoutingProperties(true, true, java.util.Set.of(),
                Map.of("refusing", endpoint, "down", endpoint),
                Map.of(LlmRoutingProperties.Task.CHAT, List.of("refusing"),
                        LlmRoutingProperties.Task.SQL, List.of("down")));
        var router = new RoutingChatModel(props, Map.of("refusing", refusing, "down", down),
                productionRegistry(), new SimpleMeterRegistry());
        var sql = org.springframework.ai.openai.OpenAiChatOptions.builder()
                .toolContext(Map.of(RoutingChatModel.TASK_CONTEXT_KEY, "SQL")).build();

        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> router.call(new Prompt("trop long"))).isInstanceOf(RuntimeException.class);
            assertThatThrownBy(() -> router.call(new Prompt("q", sql))).isInstanceOf(RuntimeException.class);
        }
        assertThat(router.endpointCircuitStates()).containsEntry("refusing", "CLOSED").containsEntry("down", "OPEN");
    }

    @Test
    void un_outil_en_cours_est_vu_par_l_execution_et_plus_apres() {
        AgentExecution execution = new AgentExecution();
        ToolContext context = new ToolContext(Map.of(AgentExecution.CONTEXT_KEY, execution,
                ToolCallRecorder.CONTEXT_KEY, new ToolCallRecorder()));
        boolean during = ToolCallRecorder.timed(context, "lent", execution::toolRunning);
        assertThat(during).isTrue();
        assertThat(execution.toolRunning()).isFalse();
        assertThatThrownBy(() -> ToolCallRecorder.timed(context, "casse", () -> {
            throw new IllegalStateException("x");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(execution.toolRunning()).isFalse();
    }
}
