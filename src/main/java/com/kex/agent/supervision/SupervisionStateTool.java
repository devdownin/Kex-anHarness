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
 * {@code supervision_state} : ce que la Control Center affiche déjà — alertes actives et état des
 * processus au dernier cycle —, en lecture seule. Sans lui, « qu'est-ce qui ne va pas en ce moment ? »
 * obligeait le modèle à refaire l'enquête outil par outil, à côté d'un constat déjà établi.
 *
 * <p>Même portée que {@link PendingDecisionsTool} : construit pour une demande, et seulement quand
 * l'appelant lit déjà la supervision. Il ne lance aucun cycle et ne tranche rien.
 */
public final class SupervisionStateTool implements ToolCallback {

    public static final String NAME = "supervision_state";

    /** Au-delà, le résultat dit combien d'alertes ou de processus sont masqués. */
    static final int MAX_ROWS = 20;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ToolDefinition DEFINITION = new DefaultToolDefinition(NAME,
            "Rend l'état de la supervision au dernier cycle : alertes actives (gravité, ancienneté, mesures et "
                    + "outil qui les fournit, `owner` : qui s'en occupe), alertes que le dernier cycle n'a pas pu "
                    + "confirmer (`alertsNotConfirmed`, ni actives ni résolues), processus qui ne sont pas OK, maintenances en cours. À appeler en "
                    + "premier pour « qu'est-ce qui ne va pas ? » ou un point de situation. C'est un relevé daté "
                    + "(`lastCycleAt`), pas une mesure en direct : sans cycle, périmé (`staleSince`) ou en échec "
                    + "(`lastCycleFailure`), l'absence d'alerte ne prouve rien, et UNKNOWN n'est pas OK. "
                    + "`hypothesis` n'est pas un fait. Lecture seule.",
            "{\"type\":\"object\",\"properties\":{}}");

    private final SupervisionService supervision;

    public SupervisionStateTool(SupervisionService supervision) {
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
        Overview overview = supervision.overview();
        List<Alert> alerts = overview.alerts();
        List<ProcessSnapshot> abnormal = overview.processes().stream()
                .filter(process -> process.state() != ProcessState.OK)
                .sorted(java.util.Comparator.comparingInt(process -> severity(process.state())))
                .toList();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("lastCycleAt", text(overview.agent().lastCycleAt()));
        data.put("staleSince", text(overview.agent().staleSince()));
        data.put("lastCycleFailure", overview.lastCycle() == null ? null : overview.lastCycle().failure());
        data.put("processesMonitored", overview.processesMonitored());
        data.put("processesOk", overview.processesOk());
        data.put("pendingDecisions", overview.pendingApprovals());
        data.put("alertCount", alerts.size());
        data.put("alerts", alerts.stream().limit(MAX_ROWS).map(SupervisionStateTool::describe).toList());
        List<AlertEpisode> unconfirmed = supervision.unconfirmedAlerts();
        data.put("alertsNotConfirmedCount", unconfirmed.size());
        data.put("alertsNotConfirmed", unconfirmed.stream().limit(MAX_ROWS).map(SupervisionStateTool::describe).toList());
        data.put("processesNotOkCount", abnormal.size());
        data.put("processesNotOk", abnormal.stream().limit(MAX_ROWS).map(SupervisionStateTool::describe).toList());
        data.put("maintenance", overview.maintenance().stream().map(window -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("processId", window.processId());
            row.put("until", text(window.until()));
            row.put("reason", window.reason());
            return row;
        }).toList());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("data", data);
        result.put("truncated", alerts.size() > MAX_ROWS || unconfirmed.size() > MAX_ROWS || abnormal.size() > MAX_ROWS);
        try {
            return JSON.writeValueAsString(result);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("État de la supervision non sérialisable", ex);
        }
    }

    private static int severity(ProcessState state) {
        return switch (state) {
            case ERROR -> 0;
            case WARNING -> 1;
            case UNKNOWN -> 2;
            case OK -> 3;
        };
    }

    private static Map<String, Object> describe(Alert alert) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", alert.id());
        row.put("processId", alert.processId());
        row.put("processName", alert.processName());
        row.put("title", alert.title());
        row.put("severity", alert.severity().name());
        row.put("occurrences", alert.occurrences());
        row.put("firstSeenAt", text(alert.firstSeenAt()));
        row.put("lastSeenAt", text(alert.lastSeenAt()));
        List<Map<String, Object>> observations = new ArrayList<>();
        if (alert.observations() != null) {
            alert.observations().forEach(observation -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("label", observation.label());
                item.put("value", observation.value());
                item.put("tool", observation.tool());
                observations.add(item);
            });
        }
        row.put("observations", observations);
        row.put("hypothesis", alert.probableCause());
        row.put("pendingDecisionId", alert.pendingDecisionId());
        if (alert.handling() != null) {
            AlertNote last = alert.handling().lastNote();
            row.put("owner", alert.handling().owner());
            row.put("lastNote", last == null ? null : last.text());
            row.put("lastNoteBy", last == null ? null : last.actor());
        }
        return row;
    }

    private static Map<String, Object> describe(AlertEpisode episode) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("processId", episode.processId());
        row.put("processName", episode.processName());
        row.put("title", episode.title());
        row.put("severity", episode.severity().name());
        row.put("lastSeenAt", text(episode.lastSeenAt()));
        row.put("reason", episode.statusReason());
        row.put("owner", episode.owner());
        return row;
    }

    private static Map<String, Object> describe(ProcessSnapshot process) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("processId", process.processId());
        row.put("processName", process.name());
        row.put("state", process.state().name());
        row.put("lastRun", text(process.lastRun()));
        row.put("delayMillis", process.delayMillis());
        row.put("note", process.note());
        row.put("coverageComplete", process.coverage() != null && process.coverage().complete());
        return row;
    }

    private static String text(Instant at) {
        return at == null ? null : at.toString();
    }
}
