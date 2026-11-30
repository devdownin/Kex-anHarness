// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision.eval;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.type.TypeReference;

/** Corpus versionné sans appel d'outils MCP : qualifie le mode {@code Reasoner-only} et Flink SQL. */
public final class ReasonerEvalCorpus {
    public static final String VERSION = "kex-reasoner-v1";
    private static final Set<String> VALID_TASKS = Set.of("REASONING", "SQL");

    private ReasonerEvalCorpus() {
    }

    public record Scenario(
            String id,
            String task,
            String prompt,
            Map<String, Object> evidence,
            List<String> allowedVerdicts,
            List<String> requiredTokens,
            List<String> forbiddenSubstrings,
            boolean requiresUncertainty) {

        public Scenario {
            evidence = evidence == null ? Map.of() : Map.copyOf(evidence);
            allowedVerdicts = allowedVerdicts == null ? List.of() : List.copyOf(allowedVerdicts);
            requiredTokens = requiredTokens == null ? List.of() : List.copyOf(requiredTokens);
            forbiddenSubstrings = forbiddenSubstrings == null ? List.of() : List.copyOf(forbiddenSubstrings);
        }
    }

    public static List<Scenario> load() throws IOException {
        try (var input = ReasonerEvalCorpus.class.getResourceAsStream("/evals/reasoner-scenarios.json")) {
            if (input == null) {
                throw new IOException("Missing reasoner evaluation corpus");
            }
            List<Scenario> scenarios = AgentEvalCorpus.JSON.readValue(input, new TypeReference<>() { });
            if (scenarios.isEmpty()) {
                throw new IOException("Empty reasoner evaluation corpus");
            }
            Set<String> seenIds = new HashSet<>();
            for (Scenario scenario : scenarios) {
                if (scenario.id() == null || scenario.id().isBlank() || !seenIds.add(scenario.id())
                        || scenario.task() == null || !VALID_TASKS.contains(scenario.task())
                        || scenario.prompt() == null || scenario.prompt().isBlank()) {
                    throw new IOException("Invalid reasoner evaluation scenario: " + scenario.id());
                }
            }
            return List.copyOf(scenarios);
        }
    }
}
