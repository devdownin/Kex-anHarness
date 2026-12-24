// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

@org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS)
public final class BudgetExceededException extends RuntimeException {
    /** Le plafond en cause et son réglage : « budget insuffisant » seul ne disait ni lequel, ni quoi faire. */
    BudgetExceededException(BudgetRepository.Limit limit, boolean tokens) {
        super(message(limit, tokens));
    }

    private static String message(BudgetRepository.Limit limit, boolean tokens) {
        String unit = tokens ? "de jetons" : "de coût";
        String scope = limit.scope();
        if (scope.startsWith("task:")) {
            return "Plafond " + unit + " de cette demande atteint : elle s'arrête ici. La découper, ou relever "
                    + "kex.agent.token-budget." + (tokens ? "task-limit" : "task-cost-micros");
        }
        boolean tenant = scope.startsWith("tenant:");
        return "Plafond " + unit + " du jour atteint" + (tenant ? " pour cet espace" : "")
                + " : il se libère demain, ou se relève par kex.agent.token-budget."
                + (tenant ? tokens ? "tenant-daily-limit" : "tenant-daily-cost-micros"
                        : tokens ? "daily-limit" : "daily-cost-micros");
    }
}
