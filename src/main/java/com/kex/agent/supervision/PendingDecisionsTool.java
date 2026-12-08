// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentExecution;
import com.kex.agent.agent.ToolCallRecorder;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * {@code pending_decisions} : les décisions qui attendent un humain, en lecture seule. Construit pour
 * une seule demande, et seulement quand l'appelant peut déjà les lire dans la Control Center
 * ({@code OPERATOR}, {@code ADMIN}) — voir {@code AgentService}.
 *
 * <p>Il ne tranche rien et n'en offre aucun moyen : approuver reste dans la Control Center et la
 * messagerie, derrière leurs verrous. Les identifiants rendus viennent du serveur ; la vue A2UI en
 * tire son lien « Examiner », jamais du texte que le modèle écrirait.
 */
public final class PendingDecisionsTool implements ToolCallback {

    public static final String NAME = "pending_decisions";

    /** Au-delà, le modèle et la vue apprennent combien sont masquées : la file reste dans la console. */
    static final int MAX_DECISIONS = 20;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ToolDefinition DEFINITION = new DefaultToolDefinition(NAME,
            "Liste les décisions de supervision qui attendent une validation humaine : processus, action "
                    + "proposée, impact estimé, observations et leur outil, arguments figés, simulation, "
                    + "expiration. Lecture seule : ne permet ni d'approuver ni de refuser.",
            "{\"type\":\"object\",\"properties\":{}}");

    private final SupervisionService supervision;

    public PendingDecisionsTool(SupervisionService supervision) {
        this.supervision = supervision;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return DEFINITION;
    }

    @Override
    public String call(String input) {
        return call(input, null);
    }

    @Override
    public String call(String input, ToolContext toolContext) {
        AgentExecution.ensureActive(toolContext);
        return ToolCallRecorder.timed(toolContext, NAME, "{}", this::read);
    }

    private String read() {
        List<Decision> pending = supervision.pending();
        List<Map<String, Object>> decisions = new ArrayList<>();
        pending.stream().limit(MAX_DECISIONS).forEach(decision -> {
            Map<String, Object> row = describe(decision);
            row.put("plannedCall", supervision.plannedCall(decision).orElse(null));
            decisions.add(row);
        });
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("pending", pending.size());
        data.put("decisions", decisions);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("data", data);
        result.put("truncated", pending.size() > decisions.size());
        try {
            return JSON.writeValueAsString(result);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Décisions non sérialisables", ex);
        }
    }

    static Map<String, Object> describe(Decision decision) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", decision.id());
        row.put("processId", decision.processId());
        row.put("processName", decision.processName());
        row.put("capability", decision.capability() == null ? null : decision.capability().name());
        row.put("action", decision.action());
        row.put("objective", decision.objective());
        row.put("estimatedImpact", decision.estimatedImpact());
        row.put("confidence", decision.confidence());
        List<Map<String, Object>> observations = new ArrayList<>();
        if (decision.observations() != null) {
            decision.observations().forEach(observation -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("label", observation.label());
                item.put("value", observation.value());
                item.put("tool", observation.tool());
                observations.add(item);
            });
        }
        row.put("observations", observations);
        row.put("actionArguments", decision.actionArguments());
        Simulation simulation = decision.simulation();
        row.put("simulation", simulation == null ? null : simulation.shown());
        row.put("decidedAt", millis(decision.decidedAt()));
        row.put("expiresAt", millis(decision.expiresAt()));
        return row;
    }

    private static Long millis(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }
}
