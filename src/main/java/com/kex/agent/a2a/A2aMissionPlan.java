// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Plan d'une mission multi-agents combinant outils MCP et agents A2A en mode séquentiel ou
 * parallèle (Phase P1 — Lot E).
 */
public record A2aMissionPlan(
        String objective,
        Mode mode,
        List<Step> steps) {

    public static final int MAX_STEPS = 16;

    public enum Mode { SEQUENTIAL, PARALLEL }

    public enum StepKind { MCP_TOOL, A2A_AGENT }

    public A2aMissionPlan {
        if (objective == null || objective.isBlank()) {
            throw new IllegalArgumentException("L'objectif de la mission ne peut pas être vide");
        }
        mode = mode == null ? Mode.PARALLEL : mode;
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("La mission doit contenir au moins une étape");
        }
        if (steps.size() > MAX_STEPS) {
            throw new IllegalArgumentException("Au plus " + MAX_STEPS + " étapes par mission");
        }
        steps = List.copyOf(steps);
    }

    public record Step(
            String id,
            StepKind kind,
            String target,
            String operation,
            Map<String, Object> arguments,
            String prompt,
            boolean required,
            Duration timeout) {

        public Step {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Identifiant d'étape requis");
            if (kind == null) throw new IllegalArgumentException("Type d'étape requis (MCP_TOOL ou A2A_AGENT)");
            if (target == null || target.isBlank()) throw new IllegalArgumentException("Cible d'étape requise");
            arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
            operation = operation == null ? "" : operation.trim();
            prompt = prompt == null ? "" : prompt.trim();
            if (kind == StepKind.MCP_TOOL && operation.isBlank()) {
                throw new IllegalArgumentException("Nom d'outil MCP requis pour l'étape '" + id + "'");
            }
            if (kind == StepKind.A2A_AGENT && prompt.isBlank()) {
                throw new IllegalArgumentException("Prompt requis pour l'étape A2A '" + id + "'");
            }
        }
    }
}
