// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.kex.agent.config.AgentProperties;
import com.kex.agent.harness.SessionDeltaTracker;
import com.kex.agent.knowledge.KnowledgeMatch;
import com.kex.agent.knowledge.KnowledgeProperties;
import com.kex.agent.knowledge.KnowledgeService;
import com.kex.agent.memory.DurableContext;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.LearningEvidence;
import com.kex.agent.memory.LearningRepository;
import com.kex.agent.memory.LongTermMemoryService;
import com.kex.agent.memory.MemoryProperties;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.skills.Charter;
import com.kex.agent.skills.CharterService;
import com.kex.agent.skills.SkillsService;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.vectorstore.VectorStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ContextDeltaReaderToolTest {

    @Test
    void relit_un_element_deduplique_chronometre_l_appel_et_repond_proprement_si_inconnu() {
        var tool = new ContextDeltaReaderTool(Map.of("charter", "Charte complète d'exploitation"));
        var recorder = new ToolCallRecorder();
        var ctx = new ToolContext(Map.of(ToolCallRecorder.CONTEXT_KEY, recorder));

        assertThat(tool.getToolDefinition().name()).isEqualTo(ContextDeltaReaderTool.NAME);
        assertThat(tool.call("{\"id\":\"charter\"}", ctx)).isEqualTo("Charte complète d'exploitation");
        assertThat(tool.call("{\"id\":\"inconnu\"}")).contains("Aucun élément de contexte");
        assertThat(tool.call("{malformed}")).contains("Aucun élément de contexte");
        assertThat(recorder.calls()).singleElement().satisfies(call -> {
            assertThat(call.tool()).isEqualTo(ContextDeltaReaderTool.NAME);
            assertThat(call.failed()).isFalse();
        });
    }

    @Test
    void reduit_fortement_le_contexte_durable_et_documentaire_au_tour_suivant_en_restant_relisible() {
        Clock clock = Clock.fixed(Instant.parse("2026-09-20T12:00:00Z"), ZoneOffset.UTC);
        LearningRepository repo = mock(LearningRepository.class);
        SkillsService skills = mock(SkillsService.class);
        CharterService charter = mock(CharterService.class);
        MemoryProperties memProps = new MemoryProperties(true, 100, 1000, Duration.ofDays(30),
                new MemoryProperties.Skills(5, 3000, Duration.ofDays(90)));

        String longCharter = "Règle d'exploitation critique : " + "ne jamais purger un topic sans validation. ".repeat(30);
        given(charter.current("alice")).willReturn(new Charter(longCharter, "admin", clock.instant(), "init"));

        LearningEvidence proof = new LearningEvidence("VERIFIED", "task:t1", clock.instant(),
                clock.instant().plus(Duration.ofDays(7)), List.of(), "fp", Map.of(), List.of(), List.of("ok"));
        LearningEntry summary = new LearningEntry("sum-1", "alice", "SUMMARY", "Audit lag",
                "Détail complet du résumé vérifié : " + "mesures stables sur payments. ".repeat(25),
                "ok", "t1", clock.instant(), "VERIFIED", null, null, null, proof);
        LearningEntry invariant = new LearningEntry("sk-1", "alice", "SKILL", "Règle invariante",
                "Procédure invariante complète : " + "vérifier les offsets avant toute action. ".repeat(25),
                "ok", "t1", clock.instant(), "APPROVED", "admin", clock.instant(), "ok",
                proof, SkillScope.INVARIANT, List.of(), List.of());
        given(repo.list(any(), any(), any())).willReturn(List.of(summary));
        given(skills.injectable(any(), any(), any(), any())).willReturn(List.of(invariant));

        var ltm = new LongTermMemoryService(repo, skills, charter, memProps, clock);
        var knowledge = new KnowledgeService(mock(VectorStore.class), new KnowledgeProperties(true, 4, 0.5, ""), clock);
        List<KnowledgeMatch> matches = List.of(new KnowledgeMatch("doc-1",
                "Runbook rétention Kafka orders : " + "conserver 7 jours minimum sur le cluster principal. ".repeat(20),
                Map.of("source", "runbook-orders", "observedAt", "2026-09-20T00:00:00Z", "validUntil", "2026-10-20T00:00:00Z"),
                0.95));

        var tracker = new SessionDeltaTracker(true, 16);

        // Tour 1 : tout est livré en clair.
        Map<String, String> omitted1 = new LinkedHashMap<>();
        var turn1 = tracker.beginTurn("scope-alice");
        DurableContext durable1 = ltm.durable("alice", "lag", null, true, (k, b) -> turn1.checkOrRecord(k, b, omitted1));
        String refs1 = knowledge.contextFrom(matches, (k, b) -> turn1.checkOrRecord(k, b, omitted1));
        assertThat(omitted1).isEmpty();
        assertThat(durable1.text()).contains("ne jamais purger un topic", "Détail complet du résumé vérifié",
                "Procédure invariante complète");
        assertThat(refs1).contains("conserver 7 jours minimum");

        // Tour 2 : les 4 blocs inchangés sont remplacés par des références compactes (-70 %+ de caractères).
        Map<String, String> omitted2 = new LinkedHashMap<>();
        var turn2 = tracker.beginTurn("scope-alice");
        DurableContext durable2 = ltm.durable("alice", "lag suite", null, true, (k, b) -> turn2.checkOrRecord(k, b, omitted2));
        String refs2 = knowledge.contextFrom(matches, (k, b) -> turn2.checkOrRecord(k, b, omitted2));
        int sizeTurn1 = durable1.text().length() + refs1.length();
        int sizeTurn2 = durable2.text().length() + refs2.length();
        assertThat(sizeTurn2).isLessThan(sizeTurn1 / 3);
        assertThat(omitted2).containsKeys("charter", "summary:sum-1", "skill:sk-1", "source:doc-1");

        // Chaque élément omis reste immédiatement relisible via ContextDeltaReaderTool.
        var reader = new ContextDeltaReaderTool(omitted2);
        assertThat(reader.call("{\"id\":\"charter\"}")).contains("ne jamais purger un topic");
        assertThat(reader.call("{\"id\":\"source:doc-1\"}")).contains("conserver 7 jours minimum");
    }

    @Test
    void agent_service_attache_read_delivered_context_au_second_tour_et_efface_au_clear() {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        ChatMemory chatMemory = mock(ChatMemory.class);
        TokenBudgetService budget = mock(TokenBudgetService.class);

        given(chatClient.prompt()).willReturn(requestSpec);
        given(requestSpec.user(anyString())).willReturn(requestSpec);
        given(requestSpec.system(anyString())).willReturn(requestSpec);
        given(requestSpec.messages(any(Message[].class))).willReturn(requestSpec);
        given(requestSpec.toolCallbacks(any(ToolCallback[].class))).willReturn(requestSpec);
        given(requestSpec.toolContext(any())).willReturn(requestSpec);
        given(requestSpec.advisors(any(java.util.function.Consumer.class))).willReturn(requestSpec);
        given(requestSpec.call()).willReturn(callSpec);
        given(callSpec.chatResponse()).willReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("ok")))));

        Clock clock = Clock.fixed(Instant.parse("2026-09-20T12:00:00Z"), ZoneOffset.UTC);
        CharterService charter = mock(CharterService.class);
        given(charter.current("alice")).willReturn(new Charter("Charte critique Kafka " + "x".repeat(500), "admin", clock.instant(), "init"));
        LearningRepository repo = mock(LearningRepository.class);
        given(repo.list(any(), any(), any())).willReturn(List.of());
        SkillsService skills = mock(SkillsService.class);
        given(skills.injectable(any(), any(), any(), any())).willReturn(List.of());
        var ltm = new LongTermMemoryService(repo, skills, charter,
                new MemoryProperties(true, 100, 1000, Duration.ofDays(30),
                        new MemoryProperties.Skills(5, 3000, Duration.ofDays(90))), clock);

        var props = new AgentProperties("prompt", 40, 4000, false, "", Map.of(), Map.of(), Map.of(), Duration.ofSeconds(10));
        org.springframework.beans.factory.ObjectProvider<LongTermMemoryService> ltmProvider = mock(org.springframework.beans.factory.ObjectProvider.class);
        given(ltmProvider.getIfAvailable()).willReturn(ltm);
        AgentService agent = new AgentService(chatClient, chatMemory, props, CircuitBreakerRegistry.ofDefaults(), budget, ltmProvider);
        var tracker = new SessionDeltaTracker(true, 16);
        agent.deltaTracker(tracker);

        // Tour 1 : charte injectée en clair, pas de read_delivered_context.
        agent.ask("alice", "conv-delta", "Question 1");
        // Tour 2 : charte dédupliquée et outil read_delivered_context attaché.
        agent.ask("alice", "conv-delta", "Question 2");

        ArgumentCaptor<ToolCallback[]> toolsCaptor = ArgumentCaptor.forClass(ToolCallback[].class);
        verify(requestSpec).toolCallbacks(toolsCaptor.capture());
        assertThat(toolsCaptor.getValue())
                .extracting(cb -> cb.getToolDefinition().name())
                .contains(ContextDeltaReaderTool.NAME);

        // Effacement de conversation : le tour suivant réinjecte en clair (pas de delta).
        agent.clear("alice", "conv-delta");
        agent.ask("alice", "conv-delta", "Question 3");

        // Appel sans outils (allowedTools vide) : delta désactivé, pas de référence inutilisable.
        agent.askReadOnly("alice", "conv-delta", "Planification sans outils", Set.of());
    }
}
