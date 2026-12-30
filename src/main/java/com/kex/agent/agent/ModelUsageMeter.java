// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;

/**
 * Ce que chaque appel au modèle a relu pendant un échange : la taille du dernier contexte envoyé, et
 * la part que le fournisseur dit avoir reprise de son cache.
 *
 * <p>Mesuré au bord du fournisseur ({@code BudgetedChatModel}) et non sur la réponse rendue à
 * l'appelant : Spring AI y additionne les tours d'outils, et cinq tours sur un contexte de 20 000
 * jetons s'y lisent « 100 000 en entrée ». Cette somme dit ce qui est facturé, pas ce qui remplit la
 * fenêtre du modèle.
 */
public final class ModelUsageMeter {

    private long prompt;
    private long cached;
    private boolean cacheKnown = true;
    private Integer lastContext;

    /** Une fois par appel au modèle, avec le relevé final de cet appel. */
    public synchronized void accept(Usage usage) {
        Integer sent = sent(usage);
        if (sent == null) return;
        lastContext = sent;
        prompt += sent;
        Long read = usage.getCacheReadInputTokens();
        // Un seul appel muet rend la part inconnue : la somme des autres passerait pour le total.
        if (read == null) cacheKnown = false;
        else cached += read;
    }

    /** Complète la consommation rendue ; sans aucun relevé, elle reste telle quelle. */
    synchronized AgentUsage complete(AgentUsage usage) {
        if (usage == null || lastContext == null) return usage;
        return new AgentUsage(usage.inputTokens(), usage.outputTokens(), lastContext, clamp(prompt),
                cacheKnown ? clamp(cached) : null);
    }

    /**
     * Tout ce que l'appel a envoyé, cache compris. Les fournisseurs ne comptent pas pareil : chez
     * OpenAI les jetons du cache sont dans {@code prompt_tokens}, chez Anthropic ils s'y ajoutent.
     */
    public static Integer sent(Usage usage) {
        if (usage == null || usage instanceof EmptyUsage || usage.getPromptTokens() == null) return null;
        long total = usage.getPromptTokens();
        Object nativeUsage = usage.getNativeUsage();
        if (nativeUsage != null && nativeUsage.getClass().getName().startsWith("com.anthropic.")) {
            total += orZero(usage.getCacheReadInputTokens()) + orZero(usage.getCacheWriteInputTokens());
        }
        return total <= 0 ? null : clamp(total);
    }

    private static long orZero(Long value) {
        return value == null ? 0 : value;
    }

    private static Integer clamp(long value) {
        return (int) Math.min(Integer.MAX_VALUE, value);
    }
}
