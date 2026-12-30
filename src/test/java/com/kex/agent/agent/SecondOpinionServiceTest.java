// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.kex.agent.agent.SecondOpinionService.Evidence;
import com.kex.agent.agent.SecondOpinionService.Opinion;
import com.kex.agent.agent.SecondOpinionService.Verdict;
import com.kex.agent.config.RoutingChatModel;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import static org.assertj.core.api.Assertions.assertThat;

class SecondOpinionServiceTest {

    private static final String RESERVES = """
            Voici : {"verdict": "réserves", "resume": "Un chiffre n'est pas prouvé.", "points": ["Le retard de 12", " "]}""";

    private final AtomicReference<Prompt> sent = new AtomicReference<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();

    private SecondOpinionService service(java.util.function.Supplier<String> reply, Duration timeout) {
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                sent.set(prompt);
                return new ChatResponse(List.of(new Generation(new AssistantMessage(reply.get()))));
            }

            @Override
            public org.springframework.ai.chat.prompt.ChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }
        };
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("chatModel", model);
        return new SecondOpinionService(beans.getBeanProvider(ChatModel.class),
                new SecondOpinionProperties(true, timeout, 1500, 200, 300), breakers, meters);
    }

    @Test
    void rend_le_verdict_et_dit_que_le_meme_modele_a_relu_faute_de_routage() {
        Opinion opinion = service(() -> RESERVES, Duration.ofSeconds(5)).review("equipe", "Quel retard ?", "12 messages",
                List.of(new Evidence("kex_consumer_lag", "2026-12-30T08:00:00Z", "{\"lag\":12}")), null);

        assertThat(opinion.verdict()).isEqualTo(Verdict.RESERVES);
        assertThat(opinion.points()).containsExactly("Le retard de 12");
        assertThat(opinion.sameModel()).isTrue();
        assertThat(meters.counter("kex.agent.second.opinion.calls", "outcome", "reserves").count()).isEqualTo(1);
    }

    @Test
    void le_relecteur_recoit_les_resultats_sans_aucun_outil_et_sur_le_budget_de_l_appelant() {
        service(() -> RESERVES, Duration.ofSeconds(5)).review("equipe", "Quel retard ?", "x".repeat(500),
                List.of(new Evidence("kex_consumer_lag", null, "{\"lag\":12}"), new Evidence("autre", null, null)), "local");

        String text = sent.get().getContents();
        assertThat(text).contains("[kex_consumer_lag]", "{\"lag\":12}", "résultat non conservé", "coupé : la suite");
        var options = (ToolCallingChatOptions) sent.get().getOptions();
        assertThat(options.getToolCallbacks()).isNullOrEmpty();
        assertThat(options.getToolContext()).containsEntry("kex.owner", "equipe")
                .containsEntry(RoutingChatModel.AVOID_CONTEXT_KEY, "local");
    }

    @Test
    void une_reponse_sans_outil_le_dit_au_relecteur() {
        service(() -> RESERVES, Duration.ofSeconds(5)).review("equipe", "q", "r", List.of(), "");

        assertThat(sent.get().getContents()).contains("Aucun outil n'a été appelé");
        assertThat(((ToolCallingChatOptions) sent.get().getOptions()).getToolContext())
                .doesNotContainKey(RoutingChatModel.AVOID_CONTEXT_KEY);
    }

    @Test
    void un_avis_illisible_en_retard_ou_en_echec_donne_une_raison_et_aucun_verdict() {
        assertThat(service(() -> "Tout va bien.", Duration.ofSeconds(5)).review("e", "q", "r", null, null))
                .satisfies(opinion -> assertThat(opinion.verdict()).isNull())
                .extracting(Opinion::reason).asString().contains("exploitable");
        assertThat(service(() -> {
            try {
                Thread.sleep(5_000);
            }
            catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return RESERVES;
        }, Duration.ofMillis(100)).review("e", "q", "r", null, null).reason()).contains("à temps");
        assertThat(service(() -> {
            throw new IllegalStateException("panne");
        }, Duration.ofSeconds(5)).review("e", "q", "r", null, null).reason()).contains("n'a pas pu");
    }

    @Test
    void un_fournisseur_declare_en_panne_n_est_pas_rappele() {
        breakers.circuitBreaker("agent-model").transitionToOpenState();

        assertThat(service(() -> RESERVES, Duration.ofSeconds(5)).review("e", "q", "r", null, null).reason())
                .contains("indisponible");
        assertThat(sent.get()).isNull();
    }

    @Test
    void un_verdict_inconnu_ou_un_json_casse_n_est_pas_devine() {
        assertThat(SecondOpinionService.parse("{\"verdict\":\"PEUT-ÊTRE\"}")).isNull();
        assertThat(SecondOpinionService.parse("{\"verdict\":")).isNull();
        assertThat(SecondOpinionService.parse("{verdict}")).isNull();
        assertThat(SecondOpinionService.parse(null)).isNull();
        assertThat(SecondOpinionService.parse("{\"verdict\":\"Désaccord\"}").points()).isEmpty();
    }

    @Test
    void borne_les_points_rendus() {
        String points = java.util.stream.IntStream.range(0, 9).mapToObj(i -> "\"" + "p".repeat(600) + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        Opinion opinion = SecondOpinionService.parse("{\"verdict\":\"ACCORD\",\"points\":[" + points + "]}");

        assertThat(opinion.points()).hasSize(SecondOpinionService.MAX_POINTS)
                .allSatisfy(point -> assertThat(point).hasSize(SecondOpinionService.MAX_POINT_LENGTH + 1));
    }
}
