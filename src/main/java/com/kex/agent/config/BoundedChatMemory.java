// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.util.List;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

/**
 * {@code MessageWindowChatMemory} borne un <em>nombre</em> de messages, jamais leur taille : une
 * trace d'exception collée dans la conversation, ou une réponse où le modèle recopie un tableau
 * entier, part telle quelle dans le prompt de chaque tour suivant jusqu'à sortir de la fenêtre.
 * Quarante messages sans plafond de taille ne bornent donc rien du tout.
 *
 * <p>Ce décorateur coupe à l'écriture, pas à la lecture : l'échange en cours voit le message
 * entier — c'est ce que l'appelant vient d'envoyer, ou ce que le modèle vient de répondre — et
 * seule sa relecture aux tours suivants est bornée. La coupe est dite explicitement dans le texte :
 * un contenu tronqué en silence se relit comme un contenu complet, et le modèle conclurait sur une
 * donnée amputée sans le savoir.
 */
public class BoundedChatMemory implements ChatMemory {

    private static final String CUT = "\n[… ";

    private final ChatMemory delegate;
    private final int maxCharacters;

    BoundedChatMemory(ChatMemory delegate, int maxCharacters) {
        this.delegate = delegate;
        this.maxCharacters = maxCharacters;
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        delegate.add(conversationId, messages.stream().map(this::bounded).toList());
    }

    @Override
    public void add(String conversationId, Message message) {
        delegate.add(conversationId, bounded(message));
    }

    @Override
    public List<Message> get(String conversationId) {
        return delegate.get(conversationId);
    }

    @Override
    public void clear(String conversationId) {
        delegate.clear(conversationId);
    }

    /**
     * Seuls les deux types que l'advisor de mémoire écrit réellement sont reconstruits — il ne
     * persiste que le message utilisateur et les générations de l'assistant. Reconstruire un type
     * qui n'arrive jamais ici serait du code que rien n'exercerait.
     */
    private Message bounded(Message message) {
        String text = message.getText();
        if (text == null || text.length() <= maxCharacters || alreadyCut(text)) {
            return message;
        }
        String cut = truncate(text);
        return switch (message) {
            case UserMessage user -> user.mutate().text(cut).build();
            case AssistantMessage assistant -> assistant.mutate().content(cut).build();
            default -> message;
        };
    }

    /** Un message relu en mémoire est-il celui-ci, entier ou coupé à l'écriture ? */
    public static boolean isSame(String stored, String original) {
        if (stored == null || original == null) return false;
        if (stored.strip().equals(original.strip())) return true;
        int cut = stored.lastIndexOf(CUT);
        return cut > 0 && stored.endsWith("…]") && original.startsWith(stored.substring(0, cut));
    }

    /** Une conversation reprise recopie des messages déjà coupés : les recouper mentirait sur ce qui manque. */
    private boolean alreadyCut(String text) {
        return text.startsWith(CUT, maxCharacters) && text.endsWith("…]");
    }

    private String truncate(String text) {
        return text.substring(0, maxCharacters)
                + (CUT + "%d caractères coupés de l'historique …]").formatted(text.length() - maxCharacters);
    }
}
