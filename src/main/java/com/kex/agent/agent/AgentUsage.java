// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * Ce que le fournisseur dit avoir consommé pour cette réponse-là. Les métriques Spring AI agrègent
 * déjà les jetons par modèle, jamais par conversation — une étiquette de conversation ferait
 * exploser la cardinalité —, si bien qu'imputer un coût à un échange précis était impossible.
 *
 * <p>Des {@code Integer}, pas des {@code int} : tous les fournisseurs ne rendent pas ces compteurs,
 * et une mesure absente n'est jamais zéro. Zéro affirmerait « rien consommé ».
 *
 * @param inputTokens   entrée facturée, tours d'outils additionnés, telle que le fournisseur la compte
 * @param contextTokens ce qu'a relu le dernier appel : la place réellement prise dans la fenêtre
 * @param promptTokens  tout ce qui a été envoyé pendant l'échange, cache compris
 * @param cachedTokens  la part de {@code promptTokens} reprise du cache ; {@code null} si un appel ne le dit pas
 */
public record AgentUsage(Integer inputTokens, Integer outputTokens, Integer contextTokens, Integer promptTokens,
                         Integer cachedTokens) {

    public AgentUsage(Integer inputTokens, Integer outputTokens) {
        this(inputTokens, outputTokens, null, null, null);
    }

    /**
     * {@code null} quand la réponse ne porte aucun compteur. {@link EmptyUsage} en fait partie :
     * il rend {@code 0} là où le fournisseur n'a rien dit, exactement la confusion que le type
     * nullable existe pour éviter.
     */
    public static AgentUsage from(ChatResponse response) {
        ChatResponseMetadata metadata = response == null ? null : response.getMetadata();
        Usage usage = metadata == null ? null : metadata.getUsage();
        if (usage == null || usage instanceof EmptyUsage) {
            return null;
        }
        return new AgentUsage(usage.getPromptTokens(), usage.getCompletionTokens());
    }

    /** Les deux compteurs sont nullables séparément ; le budget n'a besoin que de leur somme. */
    public long total() {
        return (inputTokens == null ? 0L : inputTokens.longValue()) + (outputTokens == null ? 0 : outputTokens);
    }
}
