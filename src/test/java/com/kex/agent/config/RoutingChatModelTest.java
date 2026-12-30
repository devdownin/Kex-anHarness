// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RoutingChatModelTest {

    @Test
    void validates_routing_properties() {
        LlmRoutingProperties.Endpoint ep = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OPENAI, "https://api.openai.com/v1", "key", "gpt-4o", Duration.ofSeconds(30), 4096, 0.2);

        LlmRoutingProperties props = new LlmRoutingProperties(true, false,
                Map.of("m1", ep), Map.of(LlmRoutingProperties.Task.CHAT, List.of("m1")));

        assertThat(props.route(LlmRoutingProperties.Task.CHAT)).containsExactly("m1");

        assertThatThrownBy(() -> new LlmRoutingProperties(true, false, Map.of(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void calls_primary_model_and_fails_over_on_eligible_error() {
        ChatModel m1 = mock(ChatModel.class);
        ChatModel m2 = mock(ChatModel.class);

        given(m1.call(any(Prompt.class))).willThrow(new RuntimeException(new ConnectException("connection refused")));

        ChatResponse response = new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("hello"))));
        given(m2.call(any(Prompt.class))).willReturn(response);

        LlmRoutingProperties.Endpoint ep1 = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OPENAI, "https://api.openai.com/v1", "key1", "gpt-4o", Duration.ofSeconds(30), 4096, 0.2);
        LlmRoutingProperties.Endpoint ep2 = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.ANTHROPIC, "https://api.anthropic.com", "key2", "claude-3-5-sonnet", Duration.ofSeconds(30), 4096, 0.2);

        LlmRoutingProperties props = new LlmRoutingProperties(true, false,
                Map.of("m1", ep1, "m2", ep2), Map.of(LlmRoutingProperties.Task.CHAT, List.of("m1", "m2")));

        RoutingChatModel router = new RoutingChatModel(props, Map.of("m1", m1, "m2", m2));

        ChatResponse res = router.call(new Prompt("hi"));
        assertThat(res).isEqualTo(response);

        verify(m1).call(any(Prompt.class));
        verify(m2).call(any(Prompt.class));
    }

    @Test
    void streams_with_failover() {
        ChatModel m1 = mock(ChatModel.class);
        ChatModel m2 = mock(ChatModel.class);

        given(m1.stream(any(Prompt.class))).willReturn(Flux.error(new ConnectException("down")));

        ChatResponse response = new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("chunk"))));
        given(m2.stream(any(Prompt.class))).willReturn(Flux.just(response));

        LlmRoutingProperties.Endpoint ep1 = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OLLAMA, "http://localhost:11434/v1", "kex-local", "llama3", Duration.ofSeconds(30), 4096, 0.2);
        LlmRoutingProperties.Endpoint ep2 = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.VLLM, "http://localhost:8000/v1", "kex-local", "vllm-model", Duration.ofSeconds(30), 4096, 0.2);

        LlmRoutingProperties props = new LlmRoutingProperties(true, true,
                Map.of("m1", ep1, "m2", ep2), Map.of(LlmRoutingProperties.Task.CHAT, List.of("m1", "m2")));

        RoutingChatModel router = new RoutingChatModel(props, Map.of("m1", m1, "m2", m2));

        StepVerifier.create(router.stream(new Prompt("hi")))
                .expectNext(response)
                .verifyComplete();
    }

    @Test
    void tests_eligibility_of_failures() {
        assertThat(RoutingChatModel.eligible(new ConnectException())).isTrue();
        assertThat(RoutingChatModel.eligible(new SocketTimeoutException())).isTrue();
        assertThat(RoutingChatModel.eligible(new CancellationException())).isFalse();
        assertThat(RoutingChatModel.eligible(new InterruptedException())).isFalse();
        assertThat(RoutingChatModel.eligible(new IllegalArgumentException("bad argument"))).isFalse();
    }

    @Test
    void conserve_les_options_portables_et_le_format_de_sortie_sans_fuiter_les_secrets() {
        ChatModel m1 = mock(ChatModel.class);
        ChatResponse response = new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("{}"))));
        given(m1.call(any(Prompt.class))).willReturn(response);

        LlmRoutingProperties.Endpoint ep1 = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OPENAI, "https://api.openai.com/v1", "secret-key", "gpt-4o-mini",
                Duration.ofSeconds(30), 4096, 0.2);
        LlmRoutingProperties props = new LlmRoutingProperties(true, false,
                Map.of("m1", ep1), Map.of(LlmRoutingProperties.Task.CHAT, List.of("m1")));
        RoutingChatModel router = new RoutingChatModel(props, Map.of("m1", m1));

        var format = org.springframework.ai.openai.OpenAiChatModel.ResponseFormat.builder()
                .type(org.springframework.ai.openai.OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT).build();
        var options = org.springframework.ai.openai.OpenAiChatOptions.builder()
                .model("wrong-model").maxTokens(300).temperature(0.4).topP(0.9)
                .stopSequences(List.of("END")).responseFormat(format).build();

        router.call(new Prompt("hi", options));

        var captor = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(m1).call(captor.capture());
        var forwarded = (org.springframework.ai.openai.OpenAiChatOptions) captor.getValue().getOptions();
        assertThat(forwarded.getModel()).isEqualTo("gpt-4o-mini");
        assertThat(forwarded.getMaxTokens()).isEqualTo(300);
        assertThat(forwarded.getTemperature()).isEqualTo(0.4);
        assertThat(forwarded.getTopP()).isEqualTo(0.9);
        assertThat(forwarded.getStopSequences()).containsExactly("END");
        assertThat(forwarded.getResponseFormat()).isEqualTo(format);
    }

    @Test
    void filtre_les_capacites_avant_appel_plafonne_max_tokens_et_enregistre_decision_et_metriques() {
        ChatModel reasoner = mock(ChatModel.class);
        ChatModel general = mock(ChatModel.class);
        ChatResponse response = new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("ok"))));
        given(general.call(any(Prompt.class))).willReturn(response);

        var epReasoner = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.VLLM, "http://localhost:8000/v1", null, "loopedqwen",
                Duration.ofSeconds(60), 2048, 0.1,
                new LlmRoutingProperties.Capabilities(false, true, true, 32768), Map.of());
        var epGeneral = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OPENAI, "https://api.openai.com/v1", "k", "gpt-4o",
                Duration.ofSeconds(30), 1024, 0.2,
                LlmRoutingProperties.Capabilities.FULL, Map.of("enable_thinking", false));

        var props = new LlmRoutingProperties(true, false, java.util.Set.of(),
                Map.of("reasoner", epReasoner, "general", epGeneral),
                Map.of(LlmRoutingProperties.Task.CHAT, List.of("general"),
                        LlmRoutingProperties.Task.REASONING, List.of("reasoner", "general")));
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var router = new RoutingChatModel(props, Map.of("reasoner", reasoner, "general", general), null, meters);

        var decisionRef = new java.util.concurrent.atomic.AtomicReference<RoutingDecision>();
        var callback = mock(org.springframework.ai.tool.ToolCallback.class);
        var options = org.springframework.ai.openai.OpenAiChatOptions.builder()
                .maxTokens(8000)
                .toolCallbacks(List.of(callback))
                .toolContext(Map.of(
                        RoutingChatModel.TASK_CONTEXT_KEY, "reasoning",
                        RoutingChatModel.DECISION_CONTEXT_KEY, decisionRef))
                .build();

        router.call(new Prompt("diagnostique", options));

        verify(reasoner, org.mockito.Mockito.never()).call(any(Prompt.class));
        var captor = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(general).call(captor.capture());
        var forwarded = (org.springframework.ai.openai.OpenAiChatOptions) captor.getValue().getOptions();
        assertThat(forwarded.getMaxTokens()).isEqualTo(1024);
        assertThat(forwarded.getExtraBody()).containsEntry("enable_thinking", false);

        assertThat(decisionRef.get()).isNotNull();
        assertThat(decisionRef.get().endpoint()).isEqualTo("general");
        assertThat(decisionRef.get().resolvedTask()).isEqualTo("REASONING");
        assertThat(decisionRef.get().skippedEndpoints()).containsExactly("reasoner (toolCalling=false)");
        assertThat(meters.counter("kex.model.calls", "endpoint", "general", "task", "REASONING", "outcome", "success").count())
                .isEqualTo(1.0);

        // Si aucun candidat n'a la capacité demandée (structuredOutput), échec explicite avant appel.
        var textOnly = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OLLAMA, null, null, "plain", Duration.ofSeconds(30), 2048, 0.2,
                new LlmRoutingProperties.Capabilities(true, false, true, null), Map.of());
        var propsNone = new LlmRoutingProperties(true, true, java.util.Set.of(),
                Map.of("plain", textOnly), Map.of(LlmRoutingProperties.Task.CHAT, List.of("plain")));
        var strictRouter = new RoutingChatModel(propsNone, Map.of("plain", reasoner), null, meters);
        var jsonOpts = org.springframework.ai.openai.OpenAiChatOptions.builder()
                .responseFormat(org.springframework.ai.openai.OpenAiChatModel.ResponseFormat.builder()
                        .type(org.springframework.ai.openai.OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT).build())
                .build();
        assertThatThrownBy(() -> strictRouter.call(new Prompt("json", jsonOpts)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("structuredOutput=false");
    }

    @Test
    void disjoncteur_par_endpoint_bascule_sans_couper_la_destination_saine() {
        ChatModel m1 = mock(ChatModel.class);
        ChatModel m2 = mock(ChatModel.class);
        given(m1.call(any(Prompt.class))).willThrow(new RuntimeException(new ConnectException("timeout m1")));
        ChatResponse ok = new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("ok-m2"))));
        given(m2.call(any(Prompt.class))).willReturn(ok);

        var ep1 = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.VLLM, "http://localhost:8000/v1", null, "looped", Duration.ofSeconds(30), 2048, 0.2);
        var ep2 = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OLLAMA, "http://localhost:11434/v1", null, "llama3", Duration.ofSeconds(30), 2048, 0.2);
        var props = new LlmRoutingProperties(true, true, java.util.Set.of(),
                Map.of("m1", ep1, "m2", ep2), Map.of(LlmRoutingProperties.Task.CHAT, List.of("m1", "m2")));

        var registry = io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry.ofDefaults();
        registry.addConfiguration("agent-model", io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.custom()
                .slidingWindowSize(1).minimumNumberOfCalls(1).failureRateThreshold(50).build());
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var router = new RoutingChatModel(props, Map.of("m1", m1, "m2", m2), registry, meters);

        // Premier appel : m1 échoue, ouvre son disjoncteur et bascule sur m2.
        assertThat(router.call(new Prompt("a"))).isEqualTo(ok);
        assertThat(router.endpointCircuitStates()).containsEntry("m1", "OPEN").containsEntry("m2", "CLOSED");

        // Second appel : m1 est court-circuité sans être rappelé ; m2 répond immédiatement.
        var decisionRef = new java.util.concurrent.atomic.AtomicReference<RoutingDecision>();
        var opts = org.springframework.ai.openai.OpenAiChatOptions.builder()
                .toolContext(Map.of(RoutingChatModel.DECISION_CONTEXT_KEY, decisionRef)).build();
        assertThat(router.call(new Prompt("b", opts))).isEqualTo(ok);

        verify(m1, org.mockito.Mockito.times(1)).call(any(Prompt.class));
        verify(m2, org.mockito.Mockito.times(2)).call(any(Prompt.class));
        assertThat(decisionRef.get().fallbackUsed()).isTrue();
        assertThat(decisionRef.get().endpoint()).isEqualTo("m2");
        assertThat(meters.counter("kex.model.calls", "endpoint", "m1", "task", "CHAT", "outcome", "circuit_open").count())
                .isEqualTo(1.0);
    }

    @Test
    void canary_cible_le_locataire_et_shadow_mode_a_rejoue_sans_outils_ni_budget_client() throws Exception {
        ChatModel primary = mock(ChatModel.class);
        ChatModel candidate = mock(ChatModel.class);
        ChatResponse primaryRes = new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("reponse primaire"))));
        ChatResponse candidateRes = new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("reponse shadow ok"))));
        given(primary.call(any(Prompt.class))).willReturn(primaryRes);
        given(candidate.call(any(Prompt.class))).willReturn(candidateRes);

        var epPrimary = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.VLLM, "http://localhost:8000/v1", null, "main-m", Duration.ofSeconds(30), 2048, 0.2);
        var epCanary = new LlmRoutingProperties.Endpoint(
                LlmRoutingProperties.Provider.OLLAMA, "http://localhost:11434/v1", null, "looped-m", Duration.ofSeconds(30), 2048, 0.1);

        var shadow = new LlmRoutingProperties.ShadowConfig(true, "cand", 1.0, java.util.Set.of());
        var canary = new LlmRoutingProperties.CanaryConfig("cand", 1.0, java.util.Set.of("beta-team"),
                java.util.Set.of(LlmRoutingProperties.Task.DIAGNOSTIC));
        var props = new LlmRoutingProperties(true, true, java.util.Set.of(),
                Map.of("main", epPrimary, "cand", epCanary),
                Map.of(LlmRoutingProperties.Task.CHAT, List.of("main"),
                        LlmRoutingProperties.Task.DIAGNOSTIC, List.of("main")),
                shadow, canary);
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var router = new RoutingChatModel(props, Map.of("main", primary, "cand", candidate), null, meters);

        // 1. Locataire hors canary : route primaire + shadow Mode A asynchrone sans outils ni quota locataire.
        var toolCallback = mock(org.springframework.ai.tool.ToolCallback.class);
        var decisionProd = new java.util.concurrent.atomic.AtomicReference<RoutingDecision>();
        var prodOpts = org.springframework.ai.openai.OpenAiChatOptions.builder()
                .toolCallbacks(List.of(toolCallback))
                .toolContext(Map.of(
                        RoutingChatModel.TASK_CONTEXT_KEY, "DIAGNOSTIC",
                        RoutingChatModel.DECISION_CONTEXT_KEY, decisionProd,
                        "kex.owner", "prod-team",
                        "kex.conversation-id", "conv-prod"))
                .build();
        assertThat(router.call(new Prompt("analyse lag", prodOpts))).isEqualTo(primaryRes);
        assertThat(decisionProd.get().endpoint()).isEqualTo("main");

        // Attend le thread virtuel du replay shadow Mode A (max 2 s).
        long deadline = System.currentTimeMillis() + 2000;
        while (router.recentShadowSamples().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(router.recentShadowSamples()).hasSize(1);
        ShadowSample sample = router.recentShadowSamples().getFirst();
        assertThat(sample.primaryEndpoint()).isEqualTo("main");
        assertThat(sample.shadowEndpoint()).isEqualTo("cand");
        assertThat(sample.shadowError()).isNull();
        assertThat(sample.shadowCharacters()).isEqualTo("reponse shadow ok".length());

        var shadowCaptor = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(candidate).call(shadowCaptor.capture());
        var forwardedShadow = (org.springframework.ai.model.tool.ToolCallingChatOptions) shadowCaptor.getValue().getOptions();
        assertThat(forwardedShadow.getToolCallbacks()).isEmpty();
        assertThat(forwardedShadow.getToolContext()).containsEntry("kex.owner", "kex-shadow");
        assertThat(meters.counter("kex.model.shadow", "endpoint", "cand", "task", "DIAGNOSTIC", "outcome", "ok").count())
                .isEqualTo(1.0);

        // 2. Locataire éligible canary (beta-team) : promu directement sur "cand".
        var decisionBeta = new java.util.concurrent.atomic.AtomicReference<RoutingDecision>();
        var betaOpts = org.springframework.ai.openai.OpenAiChatOptions.builder()
                .toolContext(Map.of(
                        RoutingChatModel.TASK_CONTEXT_KEY, "DIAGNOSTIC",
                        RoutingChatModel.DECISION_CONTEXT_KEY, decisionBeta,
                        "kex.owner", "beta-team",
                        "kex.conversation-id", "conv-beta"))
                .build();
        assertThat(router.call(new Prompt("analyse lag", betaOpts))).isEqualTo(candidateRes);
        assertThat(decisionBeta.get().endpoint()).isEqualTo("cand");
        assertThat(decisionBeta.get().reason()).contains("Promotion canary");
    }

    @Test
    void le_shadow_rejoue_aussi_le_flux_et_saute_un_echantillon_au_dela_du_plafond() throws Exception {
        // Le chat est un flux : sans ce rejeu, le shadow ne comparait jamais la conversation.
        ChatModel primary = mock(ChatModel.class);
        ChatModel candidate = mock(ChatModel.class);
        given(primary.stream(any(Prompt.class))).willAnswer(invocation -> Flux.just(
                new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("bon")))),
                new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("jour"))))));
        var release = new java.util.concurrent.CountDownLatch(1);
        given(candidate.call(any(Prompt.class))).willAnswer(invocation -> {
            release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return new ChatResponse(List.of(new Generation(new org.springframework.ai.chat.messages.AssistantMessage("shadow"))));
        });
        var ep = new LlmRoutingProperties.Endpoint(LlmRoutingProperties.Provider.VLLM, "http://localhost:8000/v1",
                null, "m", Duration.ofSeconds(30), 2048, 0.2);
        var props = new LlmRoutingProperties(true, true, java.util.Set.of(),
                Map.of("main", ep, "cand", ep), Map.of(LlmRoutingProperties.Task.CHAT, List.of("main")),
                new LlmRoutingProperties.ShadowConfig(true, "cand", 1.0, java.util.Set.of()), null);
        var meters = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var router = new RoutingChatModel(props, Map.of("main", primary, "cand", candidate), null, meters);

        // Les rejeux restent bloqués : le plafond se remplit, l'échantillon suivant est sauté.
        for (int i = 0; i <= RoutingChatModel.MAX_CONCURRENT_SHADOWS; i++) {
            StepVerifier.create(router.stream(new Prompt("salut"))).expectNextCount(2).verifyComplete();
        }
        assertThat(meters.counter("kex.model.shadow", "endpoint", "cand", "task", "CHAT", "outcome", "skipped").count())
                .isEqualTo(1.0);

        release.countDown();
        long deadline = System.currentTimeMillis() + 3000;
        while (router.recentShadowSamples().size() < RoutingChatModel.MAX_CONCURRENT_SHADOWS
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(router.recentShadowSamples()).hasSize(RoutingChatModel.MAX_CONCURRENT_SHADOWS);
        // Longueur du flux entier, pas du dernier fragment.
        assertThat(router.recentShadowSamples().getFirst().primaryCharacters()).isEqualTo("bonjour".length());
    }

    private static LlmRoutingProperties.Endpoint served(String model) {
        return new LlmRoutingProperties.Endpoint(LlmRoutingProperties.Provider.OPENAI, "https://api.openai.com/v1",
                "key", model, Duration.ofSeconds(30), 4096, 0.2);
    }

    private static String answering(Map<String, LlmRoutingProperties.Endpoint> endpoints,
                                    Map<LlmRoutingProperties.Task, List<String>> routes, String avoided) {
        return answering(endpoints, routes, RoutingChatModel.AVOID_CONTEXT_KEY, avoided, java.util.Set.of());
    }

    private static String answering(Map<String, LlmRoutingProperties.Endpoint> endpoints,
                                    Map<LlmRoutingProperties.Task, List<String>> routes, String key, Object avoided,
                                    java.util.Set<String> down) {
        Map<String, ChatModel> models = new java.util.HashMap<>();
        endpoints.keySet().forEach(name -> {
            ChatModel model = mock(ChatModel.class);
            if (down.contains(name)) {
                given(model.call(any(Prompt.class))).willThrow(new RuntimeException(new ConnectException("connection refused")));
            }
            else {
                given(model.call(any(Prompt.class))).willReturn(new ChatResponse(List.of(new Generation(
                        new org.springframework.ai.chat.messages.AssistantMessage(name)))));
            }
            models.put(name, model);
        });
        var options = org.springframework.ai.model.tool.ToolCallingChatOptions.builder().toolContext(Map.of(
                RoutingChatModel.TASK_CONTEXT_KEY, "REASONING", key, avoided)).build();
        return new RoutingChatModel(new LlmRoutingProperties(true, false, endpoints, routes), models)
                .call(new Prompt("relis", options)).getResult().getOutput().getText();
    }

    @Test
    void un_second_avis_va_a_un_autre_modele_y_compris_sur_la_route_de_la_conversation() {
        var endpoints = Map.of("a", served("m-a"), "b", served("m-b"), "c", served("m-c"));
        assertThat(answering(endpoints, Map.of(LlmRoutingProperties.Task.CHAT, List.of("a"),
                LlmRoutingProperties.Task.REASONING, List.of("a", "b")), "a")).isEqualTo("b");
        // « c » n'est sur aucune des deux routes : l'exploitant ne lui a pas confié les conversations.
        assertThat(answering(endpoints, Map.of(LlmRoutingProperties.Task.CHAT, List.of("a", "b"),
                LlmRoutingProperties.Task.REASONING, List.of("a"),
                LlmRoutingProperties.Task.EXTRACTION, List.of("c")), "a")).isEqualTo("b");
    }

    @Test
    void deux_endpoints_du_meme_modele_ne_font_pas_un_second_avis() {
        var endpoints = Map.of("a", served("m-a"), "a-bis", served("m-a"), "b", served("m-b"));
        assertThat(answering(endpoints, Map.of(LlmRoutingProperties.Task.CHAT, List.of("a", "a-bis", "b")), "a"))
                .isEqualTo("b");
        // Sans autre modèle, la route sert telle quelle : c'est à l'appelant de le dire.
        assertThat(answering(endpoints, Map.of(LlmRoutingProperties.Task.CHAT, List.of("a")), "a")).isEqualTo("a");
    }

    @Test
    void un_contradicteur_passe_devant_l_auteur_qui_reste_en_dernier_recours() {
        var endpoints = Map.of("a", served("m-a"), "a-bis", served("m-a"), "b", served("m-b"), "c", served("m-c"));
        var routes = Map.of(LlmRoutingProperties.Task.REASONING, List.of("a", "a-bis"),
                LlmRoutingProperties.Task.CHAT, List.of("b"), LlmRoutingProperties.Task.EXTRACTION, List.of("c"));
        String key = RoutingChatModel.AVOID_MODELS_CONTEXT_KEY;
        assertThat(answering(endpoints, routes, key, java.util.Set.of("m-a"), java.util.Set.of())).isEqualTo("b");
        // Le contradicteur est en panne : la mission continue avec l'auteur, et la décision le nomme.
        assertThat(answering(endpoints, routes, key, java.util.Set.of("m-a"), java.util.Set.of("b"))).isEqualTo("a");
        // Un nom inconnu du routage (modèle remplacé depuis) ne détourne rien.
        assertThat(answering(endpoints, routes, key, java.util.Set.of("m-ancien"), java.util.Set.of())).isEqualTo("a");
    }
}
