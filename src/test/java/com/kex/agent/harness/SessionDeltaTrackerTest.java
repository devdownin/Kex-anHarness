// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SessionDeltaTrackerTest {

    @Test
    void deduplique_au_tour_suivant_reinjecte_si_contenu_modifie_et_borne_le_nombre_de_sessions() {
        var tracker = new SessionDeltaTracker(true, 2);
        Map<String, String> omitted1 = new LinkedHashMap<>();
        var t1 = tracker.beginTurn("conv-1");
        assertThat(t1.number()).isEqualTo(1);
        assertThat(t1.checkOrRecord("source:d1", "Texte complet v1", omitted1)).isEmpty();
        assertThat(omitted1).isEmpty();

        // Tour 2 : contenu identique -> omis et collecté pour read_delivered_context.
        Map<String, String> omitted2 = new LinkedHashMap<>();
        var t2 = tracker.beginTurn("conv-1");
        assertThat(t2.checkOrRecord("source:d1", "Texte complet v1", omitted2)).hasValue(1);
        assertThat(omitted2).containsEntry("source:d1", "Texte complet v1");

        // Tour 3 : contenu modifié -> réinjecté en clair.
        Map<String, String> omitted3 = new LinkedHashMap<>();
        var t3 = tracker.beginTurn("conv-1");
        assertThat(t3.checkOrRecord("source:d1", "Texte complet v2", omitted3)).isEmpty();
        assertThat(omitted3).isEmpty();

        // Borne LRU à maxSessions=2 : conv-2 et conv-3 évincent conv-1.
        tracker.beginTurn("conv-2").checkOrRecord("k", "v", null);
        tracker.beginTurn("conv-3").checkOrRecord("k", "v", null);
        assertThat(tracker.trackedSessions()).isEqualTo(2);

        tracker.clear("conv-2");
        assertThat(tracker.trackedSessions()).isEqualTo(1);
    }

    @Test
    void desactive_par_defaut_et_valide_les_bornes() {
        var disabled = new SessionDeltaTracker(false, 10);
        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.beginTurn("conv-1").checkOrRecord("k", "v", new LinkedHashMap<>())).isEmpty();
        assertThat(new SessionDeltaTracker(true, 10).beginTurn(" ").checkOrRecord("k", "v", null)).isEmpty();

        assertThatThrownBy(() -> new SessionDeltaTracker(true, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HarnessProperties.Delta(true, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HarnessProperties.Delta(true, 10_001)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void la_compaction_efface_l_etat_delta_pour_reinjecter_le_contexte_au_tour_suivant() {
        var props = HarnessFixtures.properties("unused");
        var history = new CompactingChatMemory(new InMemoryChatMemoryRepository(), new ConversationLock(), 20000);
        List<Message> saved = List.of(
                new UserMessage("Contrainte initiale " + "a".repeat(1300)),
                new UserMessage("observation " + "b".repeat(1300)),
                new UserMessage("récent " + "c".repeat(1000)),
                new UserMessage("Question suivante"));
        history.add("conv-comp", saved);

        var tracker = new SessionDeltaTracker(true, 16);
        tracker.beginTurn("conv-comp").checkOrRecord("charter", "Charte v1", null);
        assertThat(tracker.trackedSessions()).isEqualTo(1);

        var context = HarnessFixtures.context("tenant", "conv-comp");
        context.put(ContextSession.MEMORY, "conv-comp");
        context.put(ContextSession.KEY, new ContextSession());
        var options = ToolCallingChatOptions.builder().toolContext(context).build();
        var messages = new ArrayList<Message>();
        messages.add(new SystemMessage("GOUVERNANCE"));
        messages.addAll(saved);

        var compactor = new ContextCompactor(props, HarnessFixtures.provider(ChatMemory.class, history), tracker);
        compactor.prepare(new Prompt(messages, options),
                HarnessFixtures.model(p -> HarnessFixtures.answer("Résumé de la conversation.")));

        assertThat(tracker.trackedSessions()).isZero();
        // Le tour suivant reçoit de nouveau la charte en clair.
        assertThat(tracker.beginTurn("conv-comp").checkOrRecord("charter", "Charte v1", new LinkedHashMap<>())).isEmpty();
    }
}
