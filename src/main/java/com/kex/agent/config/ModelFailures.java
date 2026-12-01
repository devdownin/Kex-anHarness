// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import com.anthropic.errors.AnthropicServiceException;
import com.kex.agent.agent.AgentTimeoutException;
import com.openai.errors.OpenAIServiceException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Ce qu'un échec d'appel au modèle dit du fournisseur. Trois lecteurs en dépendent et ne doivent pas
 * en diverger : les disjoncteurs (une panne du fournisseur, pas une requête invalide), le budget (ce
 * qui n'a pas pu être facturé) et le routage (ce qui mérite une autre destination).
 */
public final class ModelFailures {

    private ModelFailures() {
    }

    /** Code HTTP du premier refus d'un fournisseur dans la chaîne des causes, sinon {@code null}. */
    static Integer status(Throwable failure) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof OpenAIServiceException service) return service.statusCode();
            if (cause instanceof AnthropicServiceException service) return service.statusCode();
            if (cause instanceof RestClientResponseException service) return service.getStatusCode().value();
        }
        return null;
    }

    /**
     * Refus propre à cette requête : prompt trop long, paramètre ou schéma d'outil refusé. La
     * suivante passera ; compter celle-ci contre le disjoncteur couperait le modèle pour tout le
     * monde à cause d'une seule conversation.
     */
    public static boolean requestSpecific(Throwable failure) {
        Integer status = status(failure);
        return status != null && (status == 400 || status == 413 || status == 422);
    }

    /**
     * Ce qui ne doit pas ouvrir un disjoncteur de modèle : une requête refusée pour elle-même, ou le
     * plafond de l'échange atteint pendant qu'un outil MCP tournait — la lenteur d'un outil n'est
     * pas une panne du modèle.
     */
    public static boolean notAProviderOutage(Throwable failure) {
        return requestSpecific(failure)
                || failure instanceof AgentTimeoutException timeout && timeout.duringTool();
    }

    /**
     * L'appel a été refusé avant toute génération : connexion impossible, nom inconnu, disjoncteur
     * ouvert, requête rejetée (4xx hors 408) ou fournisseur surchargé (503, 529). Rien n'a pu être
     * facturé, la réservation de budget peut être rendue. Un 500, 502, 504 ou un délai dépassé
     * restent ambigus — la génération a pu avoir lieu — et gardent leur réservation.
     */
    public static boolean unbilled(Throwable failure) {
        Integer status = status(failure);
        if (status != null) {
            return status >= 400 && status < 500 && status != 408 || status == 503 || status == 529;
        }
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = failure; cause != null && visited.add(cause); cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof UnknownHostException
                    || cause instanceof CallNotPermittedException) {
                return true;
            }
        }
        return false;
    }
}
