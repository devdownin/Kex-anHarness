// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.kex.agent.config.AgentProperties;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.LongTermMemoryService;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.converter.StructuredOutputConverter;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentServiceTest {

    @Mock
    ChatClient chatClient;

    @Mock
    ChatClient.ChatClientRequestSpec requestSpec;

    @Mock
    ChatClient.CallResponseSpec callSpec;

    @Mock
    ChatMemory chatMemory;

    @Mock
    ChatClient.AdvisorSpec advisorSpec;

    @Mock
    ChatClient.StreamResponseSpec streamSpec;

    @Mock
    TokenBudgetService tokenBudget;

    @Mock
    LongTermMemoryService longTermMemory;

    private static AgentProperties properties(Duration timeout) {
        return new AgentProperties("prompt", 40, 4000, false, "", Map.of(), Map.of(), Map.of(), timeout);
    }

    private static ChatResponse response(String text) {
        return response(text, "end_turn", null);
    }

    private static ChatResponse response(String text, String finishReason, Usage usage) {
        Generation generation = new Generation(new AssistantMessage(text),
                ChatGenerationMetadata.builder().finishReason(finishReason).build());
        return usage == null
                ? new ChatResponse(List.of(generation))
                : new ChatResponse(List.of(generation), ChatResponseMetadata.builder().usage(usage).build());
    }

    private AgentService service(Duration timeout) {
        return new AgentService(chatClient, chatMemory, properties(timeout), CircuitBreakerRegistry.ofDefaults(), tokenBudget);
    }

    @SuppressWarnings("unchecked")
    private AgentService serviceWithLongTermMemory(Duration timeout) {
        given(longTermMemory.durable(anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .willReturn(com.kex.agent.memory.DurableContext.EMPTY);
        ObjectProvider<LongTermMemoryService> provider = mock(ObjectProvider.class);
        given(provider.getIfAvailable()).willReturn(longTermMemory);
        return new AgentService(chatClient, chatMemory, properties(timeout), CircuitBreakerRegistry.ofDefaults(),
                tokenBudget, provider);
    }

    private void blockingCall() {
        given(chatClient.prompt()).willReturn(requestSpec);
        given(requestSpec.user(anyString())).willReturn(requestSpec);
        given(requestSpec.advisors(any(Consumer.class))).willReturn(requestSpec);
        given(requestSpec.toolContext(any())).willReturn(requestSpec);
        given(requestSpec.call()).willReturn(callSpec);
    }

    private void streamingCall() {
        given(chatClient.prompt()).willReturn(requestSpec);
        given(requestSpec.user(anyString())).willReturn(requestSpec);
        given(requestSpec.advisors(any(Consumer.class))).willReturn(requestSpec);
        given(requestSpec.toolContext(any())).willReturn(requestSpec);
        given(requestSpec.stream()).willReturn(streamSpec);
    }

    private AgentService agentService() {
        blockingCall();
        given(callSpec.chatResponse()).willReturn(response("pong"));
        return service(Duration.ofSeconds(10));
    }

    @Test
    @SuppressWarnings("unchecked")
    void injecte_la_procedure_autoroutes_sans_elargir_les_outils_autorises() {
        blockingCall();
        given(callSpec.chatResponse()).willReturn(response("État lu"));
        given(requestSpec.system(anyString())).willReturn(requestSpec);
        given(requestSpec.messages(any(org.springframework.ai.chat.messages.Message[].class))).willReturn(requestSpec);
        given(requestSpec.toolCallbacks(any(org.springframework.ai.tool.ToolCallback[].class))).willReturn(requestSpec);
        var tool = mock(org.springframework.ai.tool.ToolCallback.class);
        given(tool.getToolDefinition()).willReturn(org.springframework.ai.tool.definition.DefaultToolDefinition.builder()
                .name("mcpautoroute__consulter_anomalies").description("Lecture").inputSchema("{}").build());
        var selection = mock(com.kex.agent.tools.ToolSelectionService.class);
        given(selection.select(anyString(), anyString(), any(), any())).willReturn(List.of(tool));
        ObjectProvider<LongTermMemoryService> memory = mock(ObjectProvider.class);
        var service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)),
                CircuitBreakerRegistry.ofDefaults(), tokenBudget, memory, selection);

        service.ask("autoroutes", "Analyse les preuves de l'audit");

        var system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        assertThat(system.getValue()).contains("prompt", "mcpautoroute__consulter_anomalies", "version_attendue");
        ArgumentCaptor<Map<String, Object>> context = ArgumentCaptor.forClass(Map.class);
        verify(requestSpec).toolContext(context.capture());
        assertThat(context.getValue().get(TaskToolPolicy.ALLOWED_TOOLS))
                .isEqualTo(java.util.Set.of("mcpautoroute__consulter_anomalies"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void un_message_qui_demande_l_etat_present_marque_son_tour_pour_relire_la_source() {
        agentService().ask("conv-1", "Je viens de créer le topic refunds à l'instant, le vois-tu ?");
        ArgumentCaptor<Map<String, Object>> fresh = ArgumentCaptor.forClass(Map.class);
        verify(requestSpec).toolContext(fresh.capture());
        assertThat(fresh.getValue()).containsEntry(com.kex.agent.tools.ToolReadCache.REFRESH, true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void un_message_ordinaire_laisse_le_cache_servir() {
        agentService().ask("conv-1", "Quels topics y a-t-il sur le cluster ?");
        ArgumentCaptor<Map<String, Object>> ordinary = ArgumentCaptor.forClass(Map.class);
        verify(requestSpec).toolContext(ordinary.capture());
        assertThat(ordinary.getValue()).doesNotContainKey(com.kex.agent.tools.ToolReadCache.REFRESH);
    }

    @Test
    void reutilise_l_identifiant_de_conversation_fourni() {
        AgentAnswer answer = agentService().ask("conv-1", "ping");

        assertThat(answer.conversationId()).isEqualTo("conv-1");
        assertThat(answer.content()).isEqualTo("pong");
    }

    @Test
    void genere_un_identifiant_quand_il_est_absent() {
        AgentAnswer answer = agentService().ask("  ", "ping");

        assertThat(answer.conversationId()).isNotBlank().isNotEqualTo("  ");
    }

    @Test
    void propage_l_identifiant_de_conversation_a_l_advisor_de_memoire() {
        Map<String, Object> params = new HashMap<>();
        given(advisorSpec.param(anyString(), any())).willAnswer(invocation -> {
            params.put(invocation.getArgument(0), invocation.getArgument(1));
            return advisorSpec;
        });

        agentService().ask("conv-42", "ping");

        ArgumentCaptor<Consumer<ChatClient.AdvisorSpec>> captor = ArgumentCaptor.forClass(Consumer.class);
        verify(requestSpec).advisors(captor.capture());
        captor.getValue().accept(advisorSpec);

        assertThat(params.get(ChatMemory.CONVERSATION_ID)).isInstanceOf(String.class).isNotEqualTo("conv-42");
    }

    @Test
    void isole_une_meme_conversation_entre_deux_principaux() {
        Map<String, Object> params = new HashMap<>();
        given(advisorSpec.param(anyString(), any())).willAnswer(invocation -> {
            params.put(invocation.getArgument(0), invocation.getArgument(1));
            return advisorSpec;
        });

        AgentService service = agentService();
        service.ask("alice", "conv-partagee", "ping");
        ArgumentCaptor<Consumer<ChatClient.AdvisorSpec>> alice = ArgumentCaptor.forClass(Consumer.class);
        verify(requestSpec).advisors(alice.capture());
        alice.getValue().accept(advisorSpec);
        Object aliceMemory = params.get(ChatMemory.CONVERSATION_ID);

        params.clear();
        service.ask("bob", "conv-partagee", "ping");
        ArgumentCaptor<Consumer<ChatClient.AdvisorSpec>> calls = ArgumentCaptor.forClass(Consumer.class);
        verify(requestSpec, org.mockito.Mockito.times(2)).advisors(calls.capture());
        calls.getAllValues().getLast().accept(advisorSpec);

        assertThat(params.get(ChatMemory.CONVERSATION_ID)).isNotEqualTo(aliceMemory);
    }

    @Test
    void purge_la_memoire_de_la_conversation() {
        service(Duration.ofSeconds(10)).clear("conv-1");

        verify(chatMemory).clear(anyString());
    }

    @Test
    void rend_les_jetons_consommes_et_le_motif_d_arret() {
        blockingCall();
        given(callSpec.chatResponse())
                .willReturn(response("coupé net", "max_tokens", new DefaultUsage(1200, 4096)));

        AgentAnswer answer = service(Duration.ofSeconds(10)).ask("conv-1", "ping");

        // Sans ce motif, une réponse coupée au plafond se lit comme une réponse complète.
        assertThat(answer.finishReason()).isEqualTo("max_tokens");
        assertThat(answer.usage()).isEqualTo(new AgentUsage(1200, 4096));
    }

    /**
     * Sans ce comptage, un cycle de supervision qui part seul (voir {@code SupervisionScheduler})
     * n'aurait aucun frein à sa dépense.
     */
    @Test
    void ne_double_pas_le_comptage_effectue_a_la_frontiere_du_modele() {
        blockingCall();
        given(callSpec.chatResponse()).willReturn(response("pong", "end_turn", new DefaultUsage(100, 200)));

        service(Duration.ofSeconds(10)).ask("conv-1", "ping");

        org.mockito.Mockito.verify(tokenBudget, org.mockito.Mockito.never()).record(org.mockito.ArgumentMatchers.any());
    }

    /** Les compteurs à zéro d'{@link EmptyUsage} diraient « rien consommé » là où rien n'est su. */
    @Test
    void ne_rend_aucun_jeton_quand_le_fournisseur_n_en_compte_pas() {
        blockingCall();
        given(callSpec.chatResponse()).willReturn(response("pong", "end_turn", new EmptyUsage()));

        assertThat(service(Duration.ofSeconds(10)).ask("conv-1", "ping").usage()).isNull();
    }

    private static ChatResponse chunk(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    @Test
    void rend_l_identifiant_avec_le_flux() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.just(chunk("pong")));

        var stream = service(Duration.ofSeconds(10)).stream(null, "ping");

        // Sans identifiant rendu, la conversation créée serait inatteignable et impurgeable.
        assertThat(stream.conversationId()).isNotBlank();
        StepVerifier.create(stream.events())
                .expectNext(new AgentEvent.Token("pong"))
                .verifyComplete();
    }

    @Test
    void le_flux_rend_le_motif_d_arret_et_les_jetons_et_n_archive_pas_une_reponse_tronquee() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.just(
                chunk("début "),
                response("coupé net", "max_tokens", new DefaultUsage(1200, 4096))));

        StepVerifier.create(serviceWithLongTermMemory(Duration.ofSeconds(10)).stream("conv-1", "analyse").events())
                .expectNext(new AgentEvent.Token("début "), new AgentEvent.Token("coupé net"))
                .expectNext(new AgentEvent.Metadata("max_tokens", new AgentUsage(1200, 4096)))
                .verifyComplete();

        verify(longTermMemory, never()).recordSuccessfulTask(any(), any(), any(), any(), any());
    }

    @Test
    void le_flux_cumule_les_jetons_sur_plusieurs_tours_d_outils_sans_doubler_les_fragments() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.just(
                response("", null, new DefaultUsage(100, 10)),
                response("", "tool_calls", new DefaultUsage(100, 25)),
                response("réponse ", null, new DefaultUsage(150, 5)),
                response("finale", "stop", new DefaultUsage(150, 20))));

        StepVerifier.create(service(Duration.ofSeconds(10)).stream("conv-1", "statut ?").events())
                .expectNext(new AgentEvent.Token("réponse "), new AgentEvent.Token("finale"))
                .expectNext(new AgentEvent.Metadata("stop", new AgentUsage(250, 45)))
                .verifyComplete();
    }

    @Test
    void le_flux_signale_apres_le_dernier_jeton_un_chiffre_qu_aucun_outil_ne_fonde() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.just(chunk("Le retard est de "), chunk("120 000 messages.")));

        StepVerifier.create(service(Duration.ofSeconds(10)).stream("conv-1", "Quel retard ?").events())
                .expectNext(new AgentEvent.Token("Le retard est de "), new AgentEvent.Token("120 000 messages."))
                .assertNext(event -> assertThat(event).isInstanceOfSatisfying(AgentEvent.Evidence.class, evidence -> {
                    assertThat(evidence.evidence().status()).isEqualTo(AnswerEvidence.Status.UNSUPPORTED);
                    assertThat(evidence.evidence().unsupported()).containsExactly("120 000");
                }))
                .verifyComplete();
    }

    @Test
    void le_flux_ne_dit_rien_d_une_reponse_sans_chiffre() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.just(chunk("Rien à signaler.")));

        StepVerifier.create(service(Duration.ofSeconds(10)).stream("conv-1", "Statut ?").events())
                .expectNext(new AgentEvent.Token("Rien à signaler."))
                .verifyComplete();
    }

    @Test
    void le_flux_interrompu_ne_porte_aucun_constat_sur_une_reponse_tronquee() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.concat(Flux.just(chunk("Le retard est de 120 000")),
                Flux.error(new IllegalStateException("coupé"))));

        StepVerifier.create(service(Duration.ofSeconds(10)).stream("conv-1", "Quel retard ?").events())
                .expectNext(new AgentEvent.Token("Le retard est de 120 000"))
                .expectError(IllegalStateException.class).verify();
    }

    @Test
    void l_appel_bloquant_porte_le_meme_constat() {
        blockingCall();
        given(callSpec.chatResponse()).willReturn(response("Le retard est de 120 000 messages."));

        AgentAnswer answer = service(Duration.ofSeconds(10)).ask("conv-1", "Quel retard ?");

        assertThat(answer.evidence().status()).isEqualTo(AnswerEvidence.Status.UNSUPPORTED);
        assertThat(answer.evidence().message()).contains("120 000");
    }

    @Test
    void coupe_un_flux_muet_qui_depasse_le_plafond() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.never());

        var stream = service(Duration.ofMillis(100)).stream("conv-1", "ping");

        StepVerifier.create(stream.events()).expectError(AgentTimeoutException.class).verify();
    }

    /**
     * Le plafond borne la durée de l'échange, pas le silence entre deux jetons : un flux qui
     * débite sans jamais se taire — vingt tours d'outils entrecoupés de texte — tiendrait sinon
     * la connexion bien au-delà de ce que kex.agent.request-timeout promet d'empêcher.
     */
    @Test
    void coupe_un_flux_bavard_qui_dure_plus_que_le_plafond() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.interval(Duration.ofMillis(10)).map(tick -> chunk("jeton ")));

        var stream = service(Duration.ofMillis(150)).stream("conv-1", "ping");

        StepVerifier.create(stream.events())
                .thenConsumeWhile(event -> event instanceof AgentEvent.Token)
                .expectError(AgentTimeoutException.class)
                .verify(Duration.ofSeconds(5));
    }

    /**
     * /chat/stream est le chemin que la console emprunte par défaut. Sans ce branchement, la
     * mémoire long-terme (résumés, compétences proposées) n'était jamais alimentée en usage
     * normal via la console — seuls ask/askStructured le faisaient.
     */
    @Test
    void alimente_la_memoire_long_terme_a_la_fin_d_un_flux_reussi() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.just(chunk("pong")));

        StepVerifier.create(serviceWithLongTermMemory(Duration.ofSeconds(10)).stream("conv-1", "ping").events())
                .expectNext(new AgentEvent.Token("pong"))
                .verifyComplete();

        verify(longTermMemory).recordSuccessfulTask(eq("kex-internal"), eq("conv-1"), eq("ping"), eq("pong"), any());
    }

    /**
     * Un flux interrompu par le plafond de durée n'a pas produit une réponse complète : l'écrire
     * dans la mémoire long-terme y ferait passer une réponse tronquée pour un échange réussi.
     */
    @Test
    void n_alimente_pas_la_memoire_long_terme_quand_le_flux_echoue_par_timeout() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.never());

        StepVerifier.create(serviceWithLongTermMemory(Duration.ofMillis(100)).stream("conv-1", "ping").events())
                .expectError(AgentTimeoutException.class).verify();

        verify(longTermMemory, never()).recordSuccessfulTask(any(), any(), any(), any(), any());
    }

    /** Même branchement que le flux, sur le chemin bloquant historique — ask/askStructured. */
    @Test
    void alimente_la_memoire_long_terme_apres_un_appel_bloquant_reussi() {
        blockingCall();
        given(callSpec.chatResponse()).willReturn(response("pong"));

        serviceWithLongTermMemory(Duration.ofSeconds(10)).ask("conv-1", "ping");

        verify(longTermMemory).recordSuccessfulTask(eq("kex-internal"), eq("conv-1"), eq("ping"), eq("pong"), any());
    }

    /**
     * Un rejeu n'est l'échange de personne : son résumé UNVERIFIED se mêlerait à ceux des vraies
     * conversations, et sa fenêtre resterait en mémoire sous un identifiant que nul ne connaît.
     */
    @Test
    @SuppressWarnings("unchecked")
    void un_rejeu_injecte_la_candidate_sous_l_allowlist_sans_trace_durable() {
        blockingCall();
        given(requestSpec.system(anyString())).willReturn(requestSpec);
        given(requestSpec.messages(any(org.springframework.ai.chat.messages.Message[].class))).willReturn(requestSpec);
        org.springframework.ai.tool.ToolCallback[][] offered = new org.springframework.ai.tool.ToolCallback[1][];
        given(requestSpec.toolCallbacks(any(org.springframework.ai.tool.ToolCallback[].class))).willAnswer(invocation -> {
            offered[0] = java.util.Arrays.stream(invocation.getArguments())
                    .map(org.springframework.ai.tool.ToolCallback.class::cast)
                    .toArray(org.springframework.ai.tool.ToolCallback[]::new);
            return requestSpec;
        });
        // Le modèle lit la candidate pendant l'échange, comme le ferait la boucle d'outils.
        given(callSpec.chatResponse()).willAnswer(invocation -> {
            offered[0][0].call("{\"id\":\"s-1\"}");
            return response("pong");
        });
        LearningEntry candidate = new LearningEntry("s-1", "ops", "SKILL", "Lag", "Procédure", "Preuve", null,
                java.time.Instant.EPOCH, "PENDING", null, null, null);
        AgentService service = serviceWithLongTermMemory(Duration.ofSeconds(10));
        given(longTermMemory.durable("ops", "le lag ?", java.util.List.of(candidate), true)).willReturn(
                new com.kex.agent.memory.DurableContext("Index des compétences", Map.of("s-1", "Procédure")));

        AgentProbe probe = service.probe("ops", "le lag ?", java.util.Set.of("kex_consumer_lag"), candidate);

        assertThat(probe.answer().content()).isEqualTo("pong");
        assertThat(probe.skillsRead()).containsExactly("s-1");
        assertThat(offered[0]).extracting(tool -> tool.getToolDefinition().name()).containsExactly(SkillReaderTool.NAME);
        verify(longTermMemory, never()).recordSuccessfulTask(any(), any(), any(), any(), any());
        // La lecture d'un rejeu n'est l'usage de personne.
        verify(longTermMemory, never()).recordSkillRead(any());
        verify(chatMemory).clear(anyString());
        ArgumentCaptor<String> system = ArgumentCaptor.forClass(String.class);
        verify(requestSpec).system(system.capture());
        assertThat(system.getValue()).isEqualTo("prompt");
        // L'index dépend de la demande : il part dans le second bloc, hors du point de cache.
        ArgumentCaptor<org.springframework.ai.chat.messages.Message> perRequest =
                ArgumentCaptor.forClass(org.springframework.ai.chat.messages.Message.class);
        verify(requestSpec).messages(perRequest.capture());
        assertThat(perRequest.getValue().getText()).contains("Index des compétences");
        ArgumentCaptor<Map<String, Object>> context = ArgumentCaptor.forClass(Map.class);
        verify(requestSpec).toolContext(context.capture());
        assertThat(context.getValue().get(TaskToolPolicy.ALLOWED_TOOLS)).isEqualTo(java.util.Set.of("kex_consumer_lag"));
    }

    @Test
    void une_lecture_d_un_vrai_echange_compte_comme_usage() {
        blockingCall();
        given(requestSpec.system(anyString())).willReturn(requestSpec);
        given(requestSpec.messages(any(org.springframework.ai.chat.messages.Message[].class))).willReturn(requestSpec);
        org.springframework.ai.tool.ToolCallback[][] offered = new org.springframework.ai.tool.ToolCallback[1][];
        given(requestSpec.toolCallbacks(any(org.springframework.ai.tool.ToolCallback[].class))).willAnswer(invocation -> {
            offered[0] = java.util.Arrays.stream(invocation.getArguments())
                    .map(org.springframework.ai.tool.ToolCallback.class::cast)
                    .toArray(org.springframework.ai.tool.ToolCallback[]::new);
            return requestSpec;
        });
        given(callSpec.chatResponse()).willAnswer(invocation -> {
            assertThat(offered[0][0].call("{\"id\":\"inventee\"}")).contains("Aucune compétence");
            assertThat(offered[0][0].call("{\"id\":\"s-1\"}")).isEqualTo("Procédure");
            return response("pong");
        });
        AgentService service = serviceWithLongTermMemory(Duration.ofSeconds(10));
        given(longTermMemory.durable("kex-internal", "ping", java.util.List.of(), true)).willReturn(
                new com.kex.agent.memory.DurableContext("Index", Map.of("s-1", "Procédure")));

        service.ask("conv-1", "ping");

        verify(longTermMemory).recordSkillRead("s-1");
        verify(longTermMemory, org.mockito.Mockito.times(1)).recordSkillRead(any());
    }

    /**
     * {@code pending_decisions} n'est offert qu'à qui lit déjà les décisions dans la Control Center :
     * un rôle CHAT, ou un appel sans authentification (cycle interne), ne le reçoit pas.
     */
    @Test
    @SuppressWarnings("unchecked")
    void les_decisions_en_attente_ne_sont_offertes_qu_aux_operateurs() {
        ObjectProvider<com.kex.agent.supervision.SupervisionService> supervision = mock(ObjectProvider.class);
        given(supervision.getIfAvailable()).willReturn(mock(com.kex.agent.supervision.SupervisionService.class));
        for (String role : List.of("OPERATOR", "ADMIN", "CHAT", "")) {
            org.mockito.Mockito.reset(requestSpec, callSpec);
            blockingCall();
            given(callSpec.chatResponse()).willReturn(response("pong"));
            org.springframework.ai.tool.ToolCallback[][] offered = { new org.springframework.ai.tool.ToolCallback[0] };
            given(requestSpec.toolCallbacks(any(org.springframework.ai.tool.ToolCallback[].class))).willAnswer(invocation -> {
                offered[0] = java.util.Arrays.stream(invocation.getArguments())
                        .map(org.springframework.ai.tool.ToolCallback.class::cast)
                        .toArray(org.springframework.ai.tool.ToolCallback[]::new);
                return requestSpec;
            });
            if (!role.isEmpty()) {
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                        new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("ops", null,
                                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role))));
            }
            try {
                AgentService service = service(Duration.ofSeconds(10));
                service.supervision(supervision);
                service.ask("ops", "conv-1", "Qu'est-ce qui attend ma validation ?");
            }
            finally {
                org.springframework.security.core.context.SecurityContextHolder.clearContext();
            }
            boolean expected = role.equals("OPERATOR") || role.equals("ADMIN");
            assertThat(java.util.Arrays.stream(offered[0]).map(tool -> tool.getToolDefinition().name()).toList())
                    .as("rôle « %s »", role)
                    .satisfies(names -> assertThat(names.contains("pending_decisions")).isEqualTo(expected))
                    .satisfies(names -> assertThat(names.contains("supervision_state")).isEqualTo(expected));
        }
    }

    /** Le croisement de topologie n'est offert que s'il est activé. */
    @Test
    void le_croisement_de_topologie_n_est_offert_qu_active() {
        for (boolean enabled : new boolean[] {true, false}) {
            org.mockito.Mockito.reset(requestSpec, callSpec);
            blockingCall();
            given(callSpec.chatResponse()).willReturn(response("pong"));
            org.springframework.ai.tool.ToolCallback[][] offered = { new org.springframework.ai.tool.ToolCallback[0] };
            given(requestSpec.toolCallbacks(any(org.springframework.ai.tool.ToolCallback[].class))).willAnswer(invocation -> {
                offered[0] = java.util.Arrays.stream(invocation.getArguments())
                        .map(org.springframework.ai.tool.ToolCallback.class::cast)
                        .toArray(org.springframework.ai.tool.ToolCallback[]::new);
                return requestSpec;
            });
            com.kex.agent.kafka.TopologyCrosscheckService topology = mock(com.kex.agent.kafka.TopologyCrosscheckService.class);
            given(topology.enabled()).willReturn(enabled);
            AgentService service = service(Duration.ofSeconds(10));
            service.topology(topology);
            service.ask("conv-1", "Quels topics du code manquent au cluster ?");
            assertThat(java.util.Arrays.stream(offered[0]).map(tool -> tool.getToolDefinition().name()).toList())
                    .as("activé : %s", enabled)
                    .satisfies(names -> assertThat(names.contains("kafka_topology_crosscheck")).isEqualTo(enabled));
        }
    }

    /** Une allowlist vide interdit tout appel : les procédures sont recopiées, jamais indexées. */
    @Test
    void sans_outil_permis_aucun_index_ni_lecteur() {
        blockingCall();
        given(callSpec.responseEntity(any(StructuredOutputConverter.class))).willReturn(
                new ResponseEntity<>(response("{}"), Map.of()));
        AgentService service = serviceWithLongTermMemory(Duration.ofSeconds(10));

        service.askStructuredReadOnly("ops", "conv-1", "plan ?", Map.of("type", "object"), java.util.Set.of());

        verify(longTermMemory).durable("ops", "plan ?", java.util.List.of(), false);
        verify(requestSpec, never()).toolCallbacks(any(org.springframework.ai.tool.ToolCallback[].class));
    }

    @Test
    void alimente_la_memoire_long_terme_apres_une_sortie_structuree_reussie() {
        blockingCall();
        given(callSpec.responseEntity(any(StructuredOutputConverter.class))).willReturn(
                new ResponseEntity<>(response("{}", "end_turn", new DefaultUsage(10, 20)), Map.of("total", 8)));

        serviceWithLongTermMemory(Duration.ofSeconds(10))
                .askStructured("conv-1", "combien ?", Map.of("type", "object"));

        verify(longTermMemory).recordSuccessfulTask(
                eq("kex-internal"), eq("conv-1"), eq("combien ?"), eq("{}"), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void adapte_la_consigne_de_sortie_structuree_selon_la_disponibilite_des_outils() {
        blockingCall();
        given(callSpec.responseEntity(any(StructuredOutputConverter.class))).willReturn(
                new ResponseEntity<>(response("{}"), Map.of()));
        AgentService service = service(Duration.ofSeconds(10));

        service.askStructured("conv-outils", "combien ?", Map.of("type", "object"));
        service.askStructuredReadOnlyForTask("ops", "conv-sql", "select 1",
                Map.of("type", "object"), "SQL", java.util.Set.of());

        ArgumentCaptor<StructuredOutputConverter<?>> converters =
                ArgumentCaptor.forClass(StructuredOutputConverter.class);
        verify(callSpec, org.mockito.Mockito.times(2)).responseEntity(converters.capture());
        assertThat(converters.getAllValues().get(0).getFormat()).contains("Appelle d'abord les outils");
        assertThat(converters.getAllValues().get(1).getFormat()).doesNotContain("outils");
    }

    @Test
    void borne_l_attente_d_un_appel_bloquant() throws InterruptedException {
        blockingCall();
        CountDownLatch interrupted = new CountDownLatch(1);
        given(callSpec.chatResponse()).willAnswer(invocation -> {
            try {
                Thread.sleep(5_000);
            }
            catch (InterruptedException ex) {
                interrupted.countDown();
                throw ex;
            }
            return response("trop tard");
        });

        AgentService service = service(Duration.ofMillis(100));

        assertThatThrownBy(() -> service.ask("conv-1", "ping"))
                .isInstanceOf(AgentTimeoutException.class)
                .extracting(ex -> ((AgentTimeoutException) ex).conversationId()).isEqualTo("conv-1");
        assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
    }

    /**
     * L'advisor de mémoire écrit le message de l'utilisateur avant l'appel au modèle. Sur échec
     * d'un échange dont l'identifiant a été tiré ici, personne ne le connaît : l'entrée resterait
     * en mémoire sans que rien ne puisse la relire ni la purger.
     */
    @Test
    void purge_une_conversation_generee_que_l_echec_rend_inatteignable() {
        blockingCall();
        given(callSpec.chatResponse()).willThrow(new IllegalStateException("fournisseur en panne"));

        assertThatThrownBy(() -> service(Duration.ofSeconds(10)).ask(null, "ping"))
                .isInstanceOf(IllegalStateException.class);

        verify(chatMemory).clear(anyString());
    }

    @Test
    void ne_purge_pas_une_conversation_nommee_par_l_appelant() {
        blockingCall();
        given(callSpec.chatResponse()).willThrow(new IllegalStateException("fournisseur en panne"));

        assertThatThrownBy(() -> service(Duration.ofSeconds(10)).ask("conv-1", "ping"))
                .isInstanceOf(IllegalStateException.class);

        // Elle reste accessible à l'appelant, qui décide seul de ce qu'elle devient.
        verify(chatMemory, never()).clear(anyString());
    }

    /**
     * Même interrompu, le worker est rejoint avant la purge finale : un fournisseur qui tarde à
     * honorer l'interruption ne peut pas réécrire ensuite une conversation générée.
     */
    @Test
    void purge_une_conversation_generee_quand_l_appel_orphelin_se_termine() {
        blockingCall();
        given(callSpec.chatResponse()).willAnswer(invocation -> {
            Thread.sleep(200);
            return response("trop tard");
        });

        AgentService service = service(Duration.ofMillis(50));

        assertThatThrownBy(() -> service.ask(null, "ping")).isInstanceOf(AgentTimeoutException.class);

        verify(chatMemory, timeout(5_000)).clear(anyString());
    }

    @Test
    void rend_une_sortie_structuree() {
        blockingCall();
        given(callSpec.responseEntity(any(StructuredOutputConverter.class))).willReturn(
                new ResponseEntity<>(response("{}", "end_turn", new DefaultUsage(10, 20)), Map.of("total", 8)));

        var answer = service(Duration.ofSeconds(10))
                .askStructured("conv-1", "combien ?", Map.of("type", "object"));

        assertThat(answer.conversationId()).isEqualTo("conv-1");
        assertThat(answer.content()).containsEntry("total", 8);
        assertThat(answer.usage()).isEqualTo(new AgentUsage(10, 20));
        assertThat(answer.finishReason()).isEqualTo("end_turn");
    }

    @Test
    void refuse_une_sortie_structuree_sans_schema() {
        AgentService service = service(Duration.ofSeconds(10));

        assertThatThrownBy(() -> service.askStructured("c", "m", Map.of()))
                .isInstanceOf(InvalidJsonSchemaException.class);
    }

    /**
     * La console parle par défaut au flux : sans le disjoncteur sur ce chemin-là, il continuait
     * d'envoyer des prompts — et de dépenser — vers un fournisseur déjà constaté en panne, pendant
     * que l'appel bloquant rendait 503 sans même l'appeler.
     */
    @Test
    void refuse_un_flux_quand_le_disjoncteur_est_ouvert() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.just(chunk("pong")));

        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        CircuitBreaker breaker = registry.circuitBreaker("agent-model");
        breaker.transitionToOpenState();

        var stream = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)), registry, tokenBudget)
                .stream("conv-1", "ping");

        StepVerifier.create(stream.events()).expectError(CallNotPermittedException.class).verify();
    }

    @Test
    void compte_l_echec_d_un_flux_dans_le_disjoncteur() {
        streamingCall();
        given(streamSpec.chatResponse()).willReturn(Flux.error(new AgentTimeoutException(Duration.ofSeconds(1), "conv-1")));

        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("agent-model", CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMinutes(1))
                .recordExceptions(AgentTimeoutException.class)
                .build());
        AgentService service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)), registry, tokenBudget);

        StepVerifier.create(service.stream("conv-1", "ping").events())
                .expectError(AgentTimeoutException.class).verify();
        StepVerifier.create(service.stream("conv-1", "ping").events())
                .expectError(AgentTimeoutException.class).verify();

        // Sans ce comptage, les échecs du flux n'ouvriraient jamais le disjoncteur : il ne
        // protégerait que la route que la console n'emprunte pas.
        StepVerifier.create(service.stream("conv-1", "ping").events())
                .expectError(CallNotPermittedException.class).verify();
    }

    @Test
    void echoue_vite_apres_plusieurs_pannes_du_fournisseur() {
        blockingCall();
        given(callSpec.chatResponse()).willThrow(new AgentTimeoutException(Duration.ofSeconds(1), "c"));

        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        registry.circuitBreaker("agent-model", CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMinutes(1))
                .recordExceptions(AgentTimeoutException.class)
                .build());
        AgentService service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)), registry, tokenBudget);

        // Les deux premiers appels échouent normalement et ouvrent le disjoncteur ; le troisième
        // n'atteint même plus le mock, faute de quoi il attendrait le plafond de temps pour rien.
        assertThatThrownBy(() -> service.ask("c", "m")).isInstanceOf(AgentTimeoutException.class);
        assertThatThrownBy(() -> service.ask("c", "m")).isInstanceOf(AgentTimeoutException.class);
        assertThatThrownBy(() -> service.ask("c", "m")).isInstanceOf(CallNotPermittedException.class);
    }

    @Test
    void completion_gate_intercepte_une_reponse_non_fondee_et_relance_au_plus_max_rejections() {
        blockingCall();
        given(requestSpec.system(anyString())).willReturn(requestSpec);
        given(requestSpec.messages(any(org.springframework.ai.chat.messages.Message[].class))).willReturn(requestSpec);
        ChatResponse ungrounded = new ChatResponse(List.of(new Generation(
                new AssistantMessage("Le lag mesuré est de 4820 messages sur orders."))));
        ChatResponse corrected = new ChatResponse(List.of(new Generation(
                new AssistantMessage("Le lag est non mesuré faute d'outil interrogé."))));
        given(callSpec.chatResponse()).willReturn(ungrounded, corrected);

        AgentService service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)),
                CircuitBreakerRegistry.ofDefaults(), tokenBudget);
        var props = new com.kex.agent.harness.HarnessProperties(null, null, null, null,
                new com.kex.agent.harness.HarnessProperties.CompletionGateConfig(true, 1),
                new com.kex.agent.harness.HarnessProperties.BudgetReminderConfig(false, 0.8));
        service.harnessProperties(props, 20);

        AgentAnswer answer = service.ask("c-gate", "Quel est le lag sur orders ?");

        assertThat(answer.content()).contains("non mesuré");
        verify(callSpec, org.mockito.Mockito.times(2)).chatResponse();
    }

    @Test
    void tool_budget_reminder_ajoute_une_notice_unique_au_seuil_de_80_pourcent() {
        var reminder = com.kex.agent.harness.ToolBudgetReminder.defaultAtEightyPercent(5);
        var recorder = new ToolCallRecorder(null, reminder);
        var ctx = new org.springframework.ai.chat.model.ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, recorder));

        String r1 = ToolCallRecorder.timed(ctx, "t1", () -> "ok1");
        String r2 = ToolCallRecorder.timed(ctx, "t2", () -> "ok2");
        String r3 = ToolCallRecorder.timed(ctx, "t3", () -> "ok3");
        String r4 = ToolCallRecorder.timed(ctx, "t4", () -> "ok4");
        String r5 = ToolCallRecorder.timed(ctx, "t5", () -> "ok5");

        assertThat(r1).isEqualTo("ok1");
        assertThat(r2).isEqualTo("ok2");
        assertThat(r3).isEqualTo("ok3");
        assertThat(r4).startsWith("ok4").contains("[Budget outils : il reste 1 appel(s) sur 5.");
        assertThat(r5).isEqualTo("ok5");
    }

    @Test
    void probe_transmet_route_task_dans_le_contexte_modele() {
        blockingCall();
        given(callSpec.chatResponse()).willReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("ok")))));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> contextCaptor = ArgumentCaptor.forClass(Map.class);

        AgentService service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)),
                CircuitBreakerRegistry.ofDefaults(), tokenBudget);

        service.probe("ops", "Vérifie les topics", java.util.Set.of("kex_list_topics"), null, "DIAGNOSTIC");

        verify(requestSpec).toolContext(contextCaptor.capture());
        assertThat(contextCaptor.getValue()).containsEntry("kex.model-task", "DIAGNOSTIC");
    }

    @Test
    @SuppressWarnings("unchecked")
    void propage_routing_decision_dans_agent_answer() {
        blockingCall();
        given(callSpec.chatResponse()).willAnswer(inv -> {
            ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
            verify(requestSpec).toolContext(captor.capture());
            var ref = (java.util.concurrent.atomic.AtomicReference<com.kex.agent.config.RoutingDecision>)
                    captor.getValue().get(com.kex.agent.config.RoutingChatModel.DECISION_CONTEXT_KEY);
            ref.set(new com.kex.agent.config.RoutingDecision("DIAGNOSTIC", "DIAGNOSTIC", "looped",
                    "VLLM", "loopedqwen", false, List.of(), "Route nominale DIAGNOSTIC"));
            return new ChatResponse(List.of(new Generation(new AssistantMessage("diag ok"))));
        });

        AgentService service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)),
                CircuitBreakerRegistry.ofDefaults(), tokenBudget);
        AgentAnswer answer = service.askForTask("ops", "c-route", "Analyse", "DIAGNOSTIC");

        assertThat(answer.routing()).isNotNull();
        assertThat(answer.routing().endpoint()).isEqualTo("looped");
        assertThat(answer.routing().model()).isEqualTo("loopedqwen");
    }

    @Test
    @SuppressWarnings("unchecked")
    void flux_sse_emet_la_decision_de_routage_dans_metadata() {
        streamingCall();
        given(streamSpec.chatResponse()).willAnswer(inv -> {
            ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
            verify(requestSpec).toolContext(captor.capture());
            var ref = (java.util.concurrent.atomic.AtomicReference<com.kex.agent.config.RoutingDecision>)
                    captor.getValue().get(com.kex.agent.config.RoutingChatModel.DECISION_CONTEXT_KEY);
            ref.set(new com.kex.agent.config.RoutingDecision("CHAT", "CHAT", "fast",
                    "OLLAMA", "gemma-4-e4b-it", false, List.of(), "Route nominale CHAT"));
            return Flux.just(chunk("bonjour"));
        });

        AgentService service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)),
                CircuitBreakerRegistry.ofDefaults(), tokenBudget);

        StepVerifier.create(service.stream("conv-sse-route", "salut").events())
                .expectNextMatches(e -> e instanceof AgentEvent.Token)
                .expectNextMatches(e -> e instanceof AgentEvent.Metadata m
                        && m.routing() != null && "fast".equals(m.routing().endpoint()))
                .verifyComplete();
    }

    @Test
    @SuppressWarnings("unchecked")
    void accepte_les_taches_etendues_dans_conversation_et_rejette_les_inconnues() {
        blockingCall();
        given(callSpec.chatResponse()).willReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("ok")))));
        ArgumentCaptor<Map<String, Object>> contextCaptor = ArgumentCaptor.forClass(Map.class);

        AgentService service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)),
                CircuitBreakerRegistry.ofDefaults(), tokenBudget);
        service.askForTask("ops", "c-reason", "analyse", "REASONING");

        verify(requestSpec).toolContext(contextCaptor.capture());
        assertThat(contextCaptor.getValue()).containsEntry("kex.model-task", "REASONING");

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                service.askForTask("ops", "c-bad", "analyse", "INCONNU"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Type de tâche inconnu");
    }

    @Test
    void n_injecte_pas_les_playbooks_outils_quand_la_liste_blanche_est_vide() {
        blockingCall();
        given(callSpec.responseEntity(any(StructuredOutputConverter.class))).willReturn(
                new ResponseEntity<>(response("{}"), Map.of("verdict", "OK")));
        AgentService service = new AgentService(chatClient, chatMemory, properties(Duration.ofSeconds(10)),
                CircuitBreakerRegistry.ofDefaults(), tokenBudget);

        service.askStructuredReadOnlyForTask("ops", "c-no-tools", "Analyse le lag et la DLQ",
                Map.of("type", "object"), "REASONING", java.util.Set.of());

        verify(requestSpec, never()).messages(any(org.springframework.ai.chat.messages.Message[].class));
    }

    @Test
    void une_reponse_coupee_garde_sa_consommation_et_son_motif() {
        blockingCall();
        ChatResponse cut = new ChatResponse(
                List.of(new org.springframework.ai.chat.model.Generation(new org.springframework.ai.chat.messages.AssistantMessage("{\"notes\": [{"),
                        org.springframework.ai.chat.metadata.ChatGenerationMetadata.builder().finishReason("max_tokens").build())),
                org.springframework.ai.chat.metadata.ChatResponseMetadata.builder()
                        .usage(new org.springframework.ai.chat.metadata.DefaultUsage(3000, 4096)).build());
        given(callSpec.responseEntity(any(StructuredOutputConverter.class))).willAnswer(call ->
                new ResponseEntity<>(cut, call.<StructuredOutputConverter<?>>getArgument(0).convert("{\"notes\": [{")));

        assertThatThrownBy(() -> serviceWithLongTermMemory(Duration.ofSeconds(10))
                .askStructuredOnce("ops", "Explique ce code", Map.of("type", "object"), "REASONING"))
                .isInstanceOfSatisfying(StructuredOutputException.class, ex -> {
                    assertThat(ex.finishReason()).isEqualToIgnoringCase("max_tokens");
                    assertThat(ex.usage().inputTokens()).isEqualTo(3000);
                    assertThat(ex.usage().outputTokens()).isEqualTo(4096);
                });
    }

    @Test
    void une_question_isolee_ne_laisse_rien_en_memoire() {
        // Une mission d'architecture en pose des centaines : ses extraits de code ne doivent pas ressortir ailleurs.
        blockingCall();
        given(callSpec.responseEntity(any(StructuredOutputConverter.class))).willReturn(
                new ResponseEntity<>(response("{}"), Map.of("notes", List.of())));
        AgentService service = serviceWithLongTermMemory(Duration.ofSeconds(10));

        assertThat(service.askStructuredOnce("ops", "Explique ce code", Map.of("type", "object"), "REASONING").content()).containsKey("notes");

        verify(longTermMemory, never()).recordSuccessfulTask(any(), any(), any(), any(), any());
        verify(chatMemory).clear(any());
    }

    @Test
    void les_modeles_a_eviter_arrivent_au_routeur() {
        blockingCall();
        given(callSpec.responseEntity(any(StructuredOutputConverter.class))).willReturn(
                new ResponseEntity<>(response("{}"), Map.of("challenges", List.of())));

        serviceWithLongTermMemory(Duration.ofSeconds(10))
                .askStructuredOnce("ops", "Réfute ce risque", Map.of("type", "object"), "REASONING", java.util.Set.of("m-a"));

        var context = ArgumentCaptor.<Map<String, Object>>captor();
        verify(requestSpec).toolContext(context.capture());
        assertThat(context.getValue()).containsEntry(com.kex.agent.config.RoutingChatModel.AVOID_MODELS_CONTEXT_KEY, java.util.Set.of("m-a"));
    }

    private AgentService remembering(org.springframework.ai.chat.memory.ChatMemory memory) {
        return new AgentService(chatClient, memory, properties(Duration.ofSeconds(10)), CircuitBreakerRegistry.ofDefaults(),
                tokenBudget);
    }

    /** Mémoire réelle, remplie par reprise d'une première copie : les clés sont celles du service. */
    private static org.springframework.ai.chat.memory.ChatMemory memory(java.util.List<org.springframework.ai.chat.messages.Message> history) {
        var real = org.springframework.ai.chat.memory.MessageWindowChatMemory.builder().maxMessages(40).build();
        var spy = org.mockito.Mockito.spy(real);
        org.mockito.Mockito.doAnswer(call -> {
            var stored = (java.util.List<?>) call.callRealMethod();
            return stored.isEmpty() ? history : stored;
        }).when(spy).get(anyString());
        return spy;
    }

    @Test
    void reprendre_a_une_question_garde_ce_qui_la_precede_sans_toucher_a_l_origine() {
        var history = java.util.List.<org.springframework.ai.chat.messages.Message>of(
                new org.springframework.ai.chat.messages.UserMessage("Quels topics ?"), new AssistantMessage("orders"),
                new org.springframework.ai.chat.messages.UserMessage("Et le retard ?"), new AssistantMessage("12"),
                new org.springframework.ai.chat.messages.UserMessage("Et le retard ?"), new AssistantMessage("15"));
        var memory = memory(history);

        String last = remembering(memory).branch("equipe", "conv-1", "Et le retard ?", 1);
        String first = remembering(memory).branch("equipe", "conv-1", "Et le retard ?", 2);

        var added = ArgumentCaptor.<java.util.List<org.springframework.ai.chat.messages.Message>>captor();
        verify(memory, org.mockito.Mockito.times(2)).add(anyString(), added.capture());
        assertThat(added.getAllValues()).containsExactly(history.subList(0, 4), history.subList(0, 2));
        assertThat(last).isNotEqualTo(first).isNotEqualTo("conv-1");
        verify(memory, never()).clear(anyString());
    }

    @Test
    void reprendre_a_la_premiere_question_repart_d_une_memoire_vide() {
        var memory = memory(java.util.List.of(new org.springframework.ai.chat.messages.UserMessage("Quels topics ?"),
                new AssistantMessage("orders")));

        assertThat(remembering(memory).branch("equipe", "conv-1", "Quels topics ?", 1)).isNotBlank();
        verify(memory, never()).add(anyString(), org.mockito.ArgumentMatchers.<java.util.List<org.springframework.ai.chat.messages.Message>>any());
    }

    @Test
    void une_question_que_la_memoire_n_a_plus_se_refuse_au_lieu_de_repartir_a_vide() {
        var memory = memory(java.util.List.of(new AssistantMessage("Résumé des échanges précédents")));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> remembering(memory).branch("equipe", "conv-1", "Quels topics ?", 1))
                .isInstanceOf(UnknownQuestionException.class).hasMessageContaining("expiré");
    }
}
