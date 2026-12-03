// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Checkpoint d'une investigation : tout ce qu'il faut pour la reprendre après un redémarrage
 * (mémoire de travail du §5.4). Immuable ; chaque transition en produit une nouvelle version, que le
 * dépôt n'accepte que si elle succède à celle qu'il tient.
 *
 * @param dedupKey clé de déduplication de l'ADR-08 ({@code locataire + source + alerte + labels})
 * @param diagnosis identifiant de l'hypothèse retenue, une fois {@code DIAGNOSED}
 */
public record Investigation(String id,
                            String tenant,
                            @JsonProperty("dedup_key") String dedupKey,
                            InvestigationState state,
                            Map<String, Object> alert,
                            InvestigationBudget budget,
                            @JsonProperty("created_at") Instant createdAt,
                            @JsonProperty("triaged_at") Instant triagedAt,
                            @JsonProperty("updated_at") Instant updatedAt,
                            @JsonProperty("tool_calls") int toolCalls,
                            long tokens,
                            List<Hypothesis> hypotheses,
                            List<ToolObservation> observations,
                            List<InvestigationEvent> events,
                            String diagnosis,
                            long version) {

    public Investigation {
        if (id == null || id.isBlank() || tenant == null || tenant.isBlank() || dedupKey == null || state == null
                || createdAt == null || budget == null) {
            throw new IllegalArgumentException("Une investigation porte un identifiant, un locataire, une clé, un état et un budget");
        }
        alert = alert == null ? Map.of() : Map.copyOf(alert);
        hypotheses = hypotheses == null ? List.of() : List.copyOf(hypotheses);
        observations = observations == null ? List.of() : List.copyOf(observations);
        events = events == null ? List.of() : List.copyOf(events);
        updatedAt = updatedAt == null ? createdAt : updatedAt;
    }

    /** Ce que l'investigation a consommé depuis le triage, horloge du harnais. */
    public Duration elapsed(Instant now) {
        return triagedAt == null ? Duration.ZERO : Duration.between(triagedAt, now);
    }

    /** Ce qui est épuisé, ou {@code null}. */
    public String exhausted(Instant now) {
        return budget.exhausted(toolCalls, tokens, elapsed(now));
    }

    Investigation transition(InvestigationState next, Instant at, String reason) {
        state.transitionTo(next);
        List<InvestigationEvent> history = new ArrayList<>(events);
        history.add(new InvestigationEvent(state, next, at, reason));
        return new Investigation(id, tenant, dedupKey, next, alert, budget, createdAt,
                next == InvestigationState.TRIAGED ? at : triagedAt, at, toolCalls, tokens, hypotheses, observations,
                history, diagnosis, version + 1);
    }

    Investigation withHypotheses(List<Hypothesis> next, String retained, Instant at) {
        return new Investigation(id, tenant, dedupKey, state, alert, budget, createdAt, triagedAt, at, toolCalls, tokens,
                next, observations, events, retained, version + 1);
    }

    Investigation withObservation(ToolObservation observation, long addedTokens, Instant at) {
        List<ToolObservation> next = new ArrayList<>(observations);
        next.add(observation);
        return new Investigation(id, tenant, dedupKey, state, alert, budget, createdAt, triagedAt, at,
                Math.addExact(toolCalls, 1), Math.addExact(tokens, addedTokens), hypotheses, next, events, diagnosis,
                version + 1);
    }

    Investigation withTokens(long addedTokens, Instant at) {
        return new Investigation(id, tenant, dedupKey, state, alert, budget, createdAt, triagedAt, at, toolCalls,
                Math.addExact(tokens, addedTokens), hypotheses, observations, events, diagnosis, version + 1);
    }
}
