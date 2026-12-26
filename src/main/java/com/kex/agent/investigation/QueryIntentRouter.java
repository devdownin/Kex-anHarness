// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * Routeur d'intention lexical déterministe ({@code < 1 ms}, sans appel LLM) inspiré de Locira
 * ({@code IntentRouter}) : pondère les canaux de rappel (lexical, topologique, temporel,
 * procédural/garde-fou) selon la nature de la question ou de l'alerte SRE.
 */
public final class QueryIntentRouter {

    public enum Intent {
        EXACT_IDENTIFIER,
        HOW_TO_RUNBOOK,
        INCIDENT_DIAGNOSIS,
        WHY_HISTORY,
        BROAD_RECALL
    }

    public enum Channel {
        LEXICAL,
        VECTOR,
        TOPOLOGY,
        TEMPORAL,
        PROCEDURAL,
        GUARDRAIL
    }

    public record RoutingPlan(Intent intent, Map<Channel, Double> weights) {
        public RoutingPlan {
            weights = Map.copyOf(weights);
        }

        public double weight(Channel channel) {
            return weights.getOrDefault(channel, 1.0);
        }
    }

    private QueryIntentRouter() {}

    public static RoutingPlan route(String query) {
        Intent intent = classify(query);
        Map<Channel, Double> w = new EnumMap<>(Channel.class);
        switch (intent) {
            case EXACT_IDENTIFIER -> {
                w.put(Channel.LEXICAL, 1.45);
                w.put(Channel.VECTOR, 0.70);
                w.put(Channel.TOPOLOGY, 0.90);
                w.put(Channel.TEMPORAL, 0.65);
                w.put(Channel.PROCEDURAL, 1.05);
                w.put(Channel.GUARDRAIL, 0.90);
            }
            case HOW_TO_RUNBOOK -> {
                w.put(Channel.LEXICAL, 1.00);
                w.put(Channel.VECTOR, 1.00);
                w.put(Channel.TOPOLOGY, 0.85);
                w.put(Channel.TEMPORAL, 0.80);
                w.put(Channel.PROCEDURAL, 1.40);
                w.put(Channel.GUARDRAIL, 1.20);
            }
            case INCIDENT_DIAGNOSIS -> {
                w.put(Channel.LEXICAL, 1.10);
                w.put(Channel.VECTOR, 1.15);
                w.put(Channel.TOPOLOGY, 1.35);
                w.put(Channel.TEMPORAL, 1.15);
                w.put(Channel.PROCEDURAL, 1.10);
                w.put(Channel.GUARDRAIL, 1.15);
            }
            case WHY_HISTORY -> {
                w.put(Channel.LEXICAL, 0.85);
                w.put(Channel.VECTOR, 1.05);
                w.put(Channel.TOPOLOGY, 1.15);
                w.put(Channel.TEMPORAL, 1.35);
                w.put(Channel.PROCEDURAL, 0.90);
                w.put(Channel.GUARDRAIL, 0.85);
            }
            case BROAD_RECALL -> {
                w.put(Channel.LEXICAL, 1.00);
                w.put(Channel.VECTOR, 1.35);
                w.put(Channel.TOPOLOGY, 1.00);
                w.put(Channel.TEMPORAL, 0.95);
                w.put(Channel.PROCEDURAL, 1.00);
                w.put(Channel.GUARDRAIL, 1.00);
            }
        }
        return new RoutingPlan(intent, w);
    }

    static Intent classify(String query) {
        if (query == null || query.isBlank()) {
            return Intent.BROAD_RECALL;
        }
        String q = query.strip().toLowerCase(Locale.ROOT);
        if (q.contains("\"") || q.contains("rb-") || q.contains("inc-") || q.contains("inv-")
                || (q.split("\\s+").length <= 3 && (q.contains(".") || q.contains("_") || q.contains("::")))) {
            return Intent.EXACT_IDENTIFIER;
        }
        if (q.startsWith("comment ") || q.startsWith("how ") || q.contains("how to")
                || q.contains("runbook") || q.contains("procédure") || q.contains("procedure")
                || q.contains("playbook") || q.contains("corriger") || q.contains("résoudre")
                || q.contains("fix ")) {
            return Intent.HOW_TO_RUNBOOK;
        }
        if (q.startsWith("pourquoi ") || q.startsWith("why ") || q.contains("historique")
                || q.contains("history") || q.contains("quand ") || q.contains("when did")
                || q.contains("décision") || q.contains("semaine dernière") || q.contains("last week")) {
            return Intent.WHY_HISTORY;
        }
        if (q.contains("lag") || q.contains("alerte") || q.contains("alert") || q.contains("incident")
                || q.contains("verrou") || q.contains("lock") || q.contains("timeout")
                || q.contains("dlq") || q.contains("rebalance") || q.contains("panne") || q.contains("erreur")) {
            return Intent.INCIDENT_DIAGNOSIS;
        }
        return Intent.BROAD_RECALL;
    }
}
