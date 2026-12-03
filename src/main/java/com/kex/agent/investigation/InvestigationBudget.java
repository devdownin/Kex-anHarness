// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.time.Duration;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Plafonds d'une investigation (§6.2) : appels d'outils, jetons facturés et durée depuis le triage.
 * Zéro lève une borne. Sans valeur écrite, « budget épuisé » ne serait pas testable : la transition
 * vers {@code ESCALATED} en dépend.
 */
public record InvestigationBudget(@JsonProperty("max_tool_calls") int maxToolCalls,
                                  @JsonProperty("max_tokens") long maxTokens,
                                  @JsonProperty("max_duration") Duration maxDuration) {

    public static final InvestigationBudget DEFAULT = new InvestigationBudget(12, 200_000, Duration.ofMinutes(10));

    public InvestigationBudget {
        if (maxToolCalls < 0 || maxTokens < 0) {
            throw new IllegalArgumentException("Un plafond d'investigation est positif ou nul");
        }
        maxDuration = maxDuration == null ? Duration.ZERO : maxDuration;
        if (maxDuration.isNegative()) {
            throw new IllegalArgumentException("Une durée d'investigation est positive ou nulle");
        }
    }

    /** Ce qui est épuisé, ou {@code null} quand il reste de quoi enquêter. */
    public String exhausted(int toolCalls, long tokens, Duration elapsed) {
        if (maxToolCalls > 0 && toolCalls >= maxToolCalls) return "appels d'outils (" + toolCalls + "/" + maxToolCalls + ")";
        if (maxTokens > 0 && tokens >= maxTokens) return "jetons (" + tokens + "/" + maxTokens + ")";
        if (!maxDuration.isZero() && elapsed != null && elapsed.compareTo(maxDuration) >= 0) {
            return "durée (" + elapsed.toSeconds() + " s/" + maxDuration.toSeconds() + " s)";
        }
        return null;
    }
}
