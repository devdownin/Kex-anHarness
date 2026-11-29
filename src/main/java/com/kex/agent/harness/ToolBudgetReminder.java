// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Rappel unique de budget d'appels d'outils inspiré de arXiv:2611.18856v1 (§F.5.1, §F.5.3, §F.5.4).
 *
 * <p>Émis une seule fois lorsque le modèle atteint {@code triggerFraction} (par défaut 80 %) de
 * {@code maxToolCalls}, afin qu'il synthétise les faits mesurés et les limites avant d'atteindre
 * la coupure dure.
 */
public final class ToolBudgetReminder {

    private final int maxToolCalls;
    private final int threshold;
    private final AtomicBoolean fired = new AtomicBoolean(false);

    public ToolBudgetReminder(int maxToolCalls, double triggerFraction) {
        if (maxToolCalls < 1) {
            throw new IllegalArgumentException("maxToolCalls doit être positif");
        }
        if (!(triggerFraction > 0.0 && triggerFraction < 1.0)) {
            throw new IllegalArgumentException("triggerFraction doit être compris entre 0 et 1");
        }
        this.maxToolCalls = maxToolCalls;
        this.threshold = Math.max(1, (int) Math.ceil(maxToolCalls * triggerFraction));
    }

    public static ToolBudgetReminder defaultAtEightyPercent(int maxToolCalls) {
        return new ToolBudgetReminder(maxToolCalls, 0.8);
    }

    public Optional<String> check(int executedCalls) {
        if (maxToolCalls < 4) return Optional.empty();
        int remaining = maxToolCalls - executedCalls;
        if (executedCalls >= threshold && remaining > 0 && fired.compareAndSet(false, true)) {
            return Optional.of("[Budget outils : il reste " + remaining + " appel(s) sur " + maxToolCalls
                    + ". Synthétisez les faits mesurés, les limites et les prochaines vérifications avant la clôture.]");
        }
        return Optional.empty();
    }

    public boolean alreadyFired() {
        return fired.get();
    }
}
