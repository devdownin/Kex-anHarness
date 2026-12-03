// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

/** Ce qui peut sortir d'un échange en flux : du texte, ou un outil qui vient de s'exécuter. */
public sealed interface AgentEvent {

    record Sources(java.util.List<com.kex.agent.knowledge.KnowledgeSource> sources) implements AgentEvent {
        public Sources { sources = java.util.List.copyOf(sources); }
    }

    record Token(String text) implements AgentEvent {
    }

    /**
     * Le constat sur les chiffres de la réponse, émis après le dernier jeton — il ne peut se faire
     * qu'une fois la réponse entière lue — et seulement quand il a quelque chose à dire.
     */
    record Evidence(AnswerEvidence.Evidence evidence) implements AgentEvent {
    }

    /**
     * Métadonnées de fin de flux : motif d'arrêt dans le vocabulaire du fournisseur, jetons
     * consommés et éventuelle décision de routage multi-modèles. Émis une fois le dernier fragment
     * reçu afin qu'une réponse coupée au plafond {@code max_tokens}/{@code length} ne se confonde
     * pas avec une réponse complète.
     */
    record Metadata(String finishReason, AgentUsage usage, com.kex.agent.config.RoutingDecision routing) implements AgentEvent {
        public Metadata(String finishReason, AgentUsage usage) {
            this(finishReason, usage, null);
        }
    }

    /**
     * Signalé dès le lancement d'un outil en flux : tant que l'appel MCP n'a pas répondu, l'opérateur
     * voit quel outil est interrogé plutôt qu'un curseur figé indiscernable d'un blocage.
     */
    record ToolStart(String tool) implements AgentEvent {
    }

    /**
     * @param stopReason motif d'arrêt déclaré par le résultat ({@code coverage.stopReason}), sinon {@code null}
     * @param measured   {@code false} si une mesure du résultat a échoué, {@code null} s'il n'en déclare aucune
     */
    record ToolCall(String tool, long durationMillis, boolean failed, String observedAt, String result,
                    String stopReason, Boolean measured) implements AgentEvent {
        public ToolCall(String tool, long durationMillis, boolean failed) {
            this(tool, durationMillis, failed, null, null);
        }

        public ToolCall(String tool, long durationMillis, boolean failed, String observedAt, String result) {
            this(tool, durationMillis, failed, observedAt, result, null, null);
        }
    }
}
