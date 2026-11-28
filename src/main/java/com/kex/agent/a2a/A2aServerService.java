// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import com.kex.agent.supervision.SupervisionService;
import reactor.core.publisher.Flux;

/**
 * Logique métier du serveur A2A v1.0.1.
 *
 * <p>Toutes les requêtes entrantes s'exécutent en lecture seule ({@link AgentService#askReadOnly})
 * sous contrôle anti-boucles et isolation stricte par locataire.
 */
public final class A2aServerService {

    private static final String PROTOCOL_VERSION = "1.0.1";

    private final A2aServerProperties serverProperties;
    private final A2aClientProperties clientProperties;
    private final AgentService agentService;
    private final SupervisionService supervision;
    private final A2aServerTaskStore taskStore;
    private final Clock clock;
    private final A2aMetrics metrics;

    public A2aServerService(A2aServerProperties serverProperties,
                            A2aClientProperties clientProperties,
                            AgentService agentService,
                            SupervisionService supervision,
                            A2aServerTaskStore taskStore,
                            Clock clock) {
        this(serverProperties, clientProperties, agentService, supervision, taskStore, clock, A2aMetrics.noop());
    }

    public A2aServerService(A2aServerProperties serverProperties,
                            A2aClientProperties clientProperties,
                            AgentService agentService,
                            SupervisionService supervision,
                            A2aServerTaskStore taskStore,
                            Clock clock,
                            A2aMetrics metrics) {
        this.serverProperties = serverProperties;
        this.clientProperties = clientProperties;
        this.agentService = agentService;
        this.supervision = supervision;
        this.taskStore = taskStore;
        this.clock = clock;
        this.metrics = metrics != null ? metrics : A2aMetrics.noop();
    }

    /**
     * Publie l'Agent Card A2A v1.0.1 expurgée de toute topologie interne (aucun nom de cluster,
     * topic, secret ou compétence privée n'y figure).
     */
    public A2aAgentCard agentCard() {
        return new A2aAgentCard(
                serverProperties.agentName(),
                serverProperties.agentDescription(),
                PROTOCOL_VERSION,
                List.of(new A2aAgentCard.InterfaceEndpoint(
                        serverProperties.publicBaseUrl() + "/api/agent/a2a/v1",
                        "JSONRPC",
                        PROTOCOL_VERSION)),
                new A2aAgentCard.Capabilities(true, false),
                List.of(
                        new A2aAgentCard.Skill("kex-diagnose", "Diagnostic opérationnel (lecture seule)",
                                "Analyse des symptômes et preuves observables sans action mutante."),
                        new A2aAgentCard.Skill("kex-supervision-overview", "Synthèse de supervision",
                                "Restitution de l'état de supervision, alertes et limites connues.")),
                false).validated();
    }

    /** Exécute {@code message/send} en lecture seule après contrôle anti-boucles. */
    public A2aTask handleMessageSend(String tenant, String actor, String message, String contextId,
                                     String hopCountHeader, String maxDepthHeader, String visitedHeader) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Le message A2A ne peut pas être vide");
        }
        verifyInboundDelegation(hopCountHeader, maxDepthHeader, visitedHeader);

        String taskId = UUID.randomUUID().toString();
        String effectiveContextId = (contextId == null || contextId.isBlank()) ? UUID.randomUUID().toString() : contextId.trim();
        String startedAt = clock.instant().toString();
        taskStore.put(tenant, new A2aTask(taskId, effectiveContextId, A2aTaskState.TASK_STATE_WORKING,
                "Traitement en cours", List.of(), startedAt, clientProperties.selfAgentId()));

        long startNanos = System.nanoTime();
        try {
            // Exécution strictement en lecture seule : aucun appel mutant ne part sans validation humaine.
            AgentAnswer answer = agentService.askReadOnly(tenant, effectiveContextId, message,
                    serverProperties.readOnlyTools());
            String completedAt = clock.instant().toString();
            String content = answer.content() == null ? "" : answer.content();
            A2aTask completed = new A2aTask(
                    taskId,
                    answer.conversationId() != null ? answer.conversationId() : effectiveContextId,
                    A2aTaskState.TASK_STATE_COMPLETED,
                    content,
                    List.of(new A2aTask.Artifact("art-" + taskId, "response", "text/markdown", content)),
                    completedAt,
                    clientProperties.selfAgentId());
            taskStore.put(tenant, completed);
            supervision.auditAction(actor, "Tâche A2A exécutée (message/send)", "Tâche " + taskId + " terminée");
            metrics.recordServerRequest("message/send", "ok", (System.nanoTime() - startNanos) / 1_000_000);
            return completed;
        }
        catch (RuntimeException ex) {
            String failedAt = clock.instant().toString();
            A2aTask failed = new A2aTask(taskId, effectiveContextId, A2aTaskState.TASK_STATE_FAILED,
                    "Traitement A2A interrompu", List.of(), failedAt, clientProperties.selfAgentId());
            taskStore.put(tenant, failed);
            supervision.auditAction(actor, "Tâche A2A en échec (message/send)", "Tâche " + taskId);
            metrics.recordServerRequest("message/send", "error", (System.nanoTime() - startNanos) / 1_000_000);
            return failed;
        }
    }

    public Optional<A2aTask> getTask(String tenant, String taskId) {
        return taskStore.find(tenant, taskId);
    }

    /**
     * Exécute {@code message/stream} en lecture seule et émet les statuts et fragments au fil de
     * l'eau. Enregistre la tâche dans {@link A2aServerTaskStore} et journalise l'audit au terme.
     */
    public Flux<A2aStreamEvent> handleMessageStream(String tenant, String actor, String message, String contextId,
                                                    String hopCountHeader, String maxDepthHeader, String visitedHeader) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Le message A2A ne peut pas être vide");
        }
        verifyInboundDelegation(hopCountHeader, maxDepthHeader, visitedHeader);

        String taskId = UUID.randomUUID().toString();
        String effectiveContextId = (contextId == null || contextId.isBlank())
                ? UUID.randomUUID().toString() : contextId.trim();
        String startedAt = clock.instant().toString();
        taskStore.put(tenant, new A2aTask(taskId, effectiveContextId, A2aTaskState.TASK_STATE_WORKING,
                "Traitement en cours", List.of(), startedAt, clientProperties.selfAgentId()));

        AgentStream stream = agentService.streamReadOnly(tenant, effectiveContextId, message,
                serverProperties.readOnlyTools());
        String finalContextId = stream.conversationId() != null ? stream.conversationId() : effectiveContextId;
        StringBuilder accumulated = new StringBuilder();

        A2aStreamEvent startEvent = new A2aStreamEvent(taskId, A2aTaskState.TASK_STATE_WORKING,
                "", false, startedAt, clientProperties.selfAgentId());

        Flux<A2aStreamEvent> chunks = stream.events()
                .ofType(AgentEvent.Token.class)
                .filter(tok -> tok.text() != null && !tok.text().isEmpty())
                .map(tok -> {
                    accumulated.append(tok.text());
                    return new A2aStreamEvent(taskId, A2aTaskState.TASK_STATE_WORKING,
                            tok.text(), false, clock.instant().toString(), clientProperties.selfAgentId());
                });

        Flux<A2aStreamEvent> completion = Flux.defer(() -> {
            String completedAt = clock.instant().toString();
            String content = accumulated.toString();
            A2aTask completed = new A2aTask(
                    taskId,
                    finalContextId,
                    A2aTaskState.TASK_STATE_COMPLETED,
                    content,
                    List.of(new A2aTask.Artifact("art-" + taskId, "response", "text/markdown", content)),
                    completedAt,
                    clientProperties.selfAgentId());
            taskStore.put(tenant, completed);
            supervision.auditAction(actor, "Tâche A2A exécutée (message/stream)", "Tâche " + taskId + " terminée");
            return Flux.just(new A2aStreamEvent(taskId, A2aTaskState.TASK_STATE_COMPLETED,
                    "", true, completedAt, clientProperties.selfAgentId()));
        });

        return Flux.concat(Flux.just(startEvent), chunks, completion)
                .onErrorResume(RuntimeException.class, ex -> {
                    String failedAt = clock.instant().toString();
                    A2aTask failed = new A2aTask(taskId, finalContextId, A2aTaskState.TASK_STATE_FAILED,
                            "Traitement A2A interrompu", List.of(), failedAt, clientProperties.selfAgentId());
                    taskStore.put(tenant, failed);
                    supervision.auditAction(actor, "Tâche A2A en échec (message/stream)", "Tâche " + taskId);
                    return Flux.just(new A2aStreamEvent(taskId, A2aTaskState.TASK_STATE_FAILED,
                            "Traitement A2A interrompu", true, failedAt, clientProperties.selfAgentId()));
                });
    }

    /** Retourne l'instantané courant d'une tâche pour {@code tasks/resubscribe} (isolé par locataire). */
    public Optional<A2aStreamEvent> resubscribeTask(String tenant, String taskId) {
        return taskStore.find(tenant, taskId)
                .map(task -> new A2aStreamEvent(
                        task.id(),
                        task.state(),
                        task.statusMessage(),
                        task.state().isTerminal(),
                        task.observedAt(),
                        task.remoteAgentId()));
    }

    public Optional<A2aTask> cancelTask(String tenant, String actor, String taskId) {
        Optional<A2aTask> canceled = taskStore.cancel(tenant, taskId, clock.instant().toString());
        canceled.ifPresent(t -> supervision.auditAction(actor, "Annulation tâche A2A", "Tâche " + t.id()));
        return canceled;
    }

    private void verifyInboundDelegation(String hopCountHeader, String maxDepthHeader, String visitedHeader) {
        int hopCount = parseNonNegativeInt(hopCountHeader, 0);
        int maxDepth = parsePositiveInt(maxDepthHeader, clientProperties.maxDepth());
        int effectiveMax = Math.min(maxDepth, clientProperties.maxDepth());
        if (hopCount > effectiveMax) {
            throw new A2aDelegationLoopException(
                    "Profondeur de délégation A2A dépassée (" + hopCount + "/" + effectiveMax + ")");
        }
        if (visitedHeader != null && !visitedHeader.isBlank()) {
            List<String> visited = Arrays.stream(visitedHeader.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
            // L'appelant ajoute sa cible en fin de liste : une boucle n'existe que si notre
            // identifiant apparaît déjà AVANT le dernier maillon, ou plusieurs fois.
            long occurrences = visited.stream()
                    .filter(v -> v.equalsIgnoreCase(clientProperties.selfAgentId()))
                    .count();
            boolean alreadyVisitedEarlier = occurrences > 1
                    || (occurrences == 1 && !visited.getLast().equalsIgnoreCase(clientProperties.selfAgentId()));
            if (alreadyVisitedEarlier) {
                throw new A2aDelegationLoopException(
                        "Boucle de délégation A2A détectée pour '" + clientProperties.selfAgentId() + "'");
            }
        }
    }

    private static int parseNonNegativeInt(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            int value = Integer.parseInt(raw.trim());
            return Math.max(0, value);
        }
        catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int parsePositiveInt(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? value : fallback;
        }
        catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
