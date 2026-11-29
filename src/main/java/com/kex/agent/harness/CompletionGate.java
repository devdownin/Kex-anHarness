// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.harness;

import java.util.List;
import java.util.Locale;

import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AnswerEvidence;
import com.kex.agent.knowledge.KnowledgeSource;

/**
 * Verrou borné pré-clôture inspiré de {@code ExecutionGatingInterlock} (arXiv:2611.18856v1 §F.2).
 *
 * <p>Intercepte au plus {@code maxRejections} fois une réponse qui semble conclure prématurément
 * (après un échec d'outil non signalé, ou avec des chiffres non fondés alors que des outils en
 * lecture étaient disponibles), sans jamais bloquer indéfiniment la fin d'un échange.
 */
public final class CompletionGate {

    private static final List<String> FAILURE_MARKERS = List.of(
            "échec", "échoué", "erreur", "indisponible", "impossible", "injoignable",
            "incomplet", "non mesuré", "non vérifié", "échou", "failed", "error", "unavailable", "timeout");

    private final int maxRejections;

    public CompletionGate(int maxRejections) {
        if (maxRejections < 1 || maxRejections > 3) {
            throw new IllegalArgumentException("maxRejections doit être compris entre 1 et 3");
        }
        this.maxRejections = maxRejections;
    }

    public record Decision(boolean intercept, String reason, String guidance) {
        public static Decision allow() {
            return new Decision(false, null, null);
        }

        public static Decision reject(String reason, String guidance) {
            return new Decision(true, reason, guidance);
        }
    }

    public Decision evaluate(String candidateAnswer,
                             String userMessage,
                             List<AgentEvent.ToolCall> calls,
                             List<KnowledgeSource> sources,
                             boolean toolsAvailable,
                             int consecutiveRejections) {
        if (consecutiveRejections >= maxRejections) {
            return Decision.allow();
        }
        String answer = candidateAnswer == null ? "" : candidateAnswer.trim();
        List<AgentEvent.ToolCall> safeCalls = calls == null ? List.of() : calls;
        List<KnowledgeSource> safeSources = sources == null ? List.of() : sources;

        if (!safeCalls.isEmpty() && safeCalls.getLast().failed() && !acknowledgesFailure(answer)) {
            String tool = safeCalls.getLast().tool();
            return Decision.reject("LAST_TOOL_FAILED",
                    "Le dernier appel d'outil (" + tool + ") a échoué et votre réponse ne le signale pas. "
                            + "Vérifiez avec un autre outil en lecture si pertinent ou mentionnez explicitement "
                            + "l'échec et les données manquantes.");
        }

        if (toolsAvailable && safeCalls.isEmpty() && !answer.isEmpty()) {
            AnswerEvidence.Evidence verdict = AnswerEvidence.check(answer, userMessage == null ? "" : userMessage,
                    safeCalls, safeSources);
            if (verdict.worthSaying()) {
                return Decision.reject("UNGROUNDED_WITHOUT_TOOLS",
                        "Votre réponse avance des chiffres ou états sans aucun appel d'outil vérifié. "
                                + "Interrogez les outils disponibles ou précisez explicitement ce qui n'est pas mesuré.");
            }
        }

        return Decision.allow();
    }

    private static boolean acknowledgesFailure(String answer) {
        String lower = answer.toLowerCase(Locale.ROOT);
        return FAILURE_MARKERS.stream().anyMatch(lower::contains);
    }
}
