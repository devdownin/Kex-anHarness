// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import com.kex.agent.agent.AgentAnswer;
import com.kex.agent.agent.AgentEvent;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStream;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.ui.A2ui;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Logique métier du serveur A2A v1.0.1.
 *
 * <p>Toutes les requêtes entrantes s'exécutent en lecture seule ({@link AgentService#askReadOnly})
 * sous contrôle anti-boucles et isolation stricte par locataire.
 */
public final class A2aServerService {

    /** Major.Minor : la version de correctif ne se publie pas (spécification §3.6). */
    static final String PROTOCOL_VERSION = "1.0";

    private final A2aServerProperties serverProperties;
    private final A2aClientProperties clientProperties;
    private final AgentService agentService;
    private final SupervisionService supervision;
    private final A2aServerTaskStore taskStore;
    private final Clock clock;
    private final A2aMetrics metrics;
    private final String agentVersion;
    private final Map<String, RunningTask> running = new ConcurrentHashMap<>();
    private Duration resubscribePoll = Duration.ofSeconds(1);
    private boolean views;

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
        this(serverProperties, clientProperties, agentService, supervision, taskStore, clock, metrics, "unknown");
    }

    public A2aServerService(A2aServerProperties serverProperties,
                            A2aClientProperties clientProperties,
                            AgentService agentService,
                            SupervisionService supervision,
                            A2aServerTaskStore taskStore,
                            Clock clock,
                            A2aMetrics metrics,
                            String agentVersion) {
        this.agentVersion = agentVersion == null || agentVersion.isBlank() ? "unknown" : agentVersion;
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
                agentVersion,
                List.of(new A2aAgentCard.InterfaceEndpoint(
                        serverProperties.publicBaseUrl() + "/api/agent/a2a/v1",
                        "JSONRPC",
                        PROTOCOL_VERSION)),
                new A2aAgentCard.Capabilities(true, false, false, extensions()),
                skills(),
                List.of("text/plain"),
                List.of("text/markdown"),
                // Clé d'API Kex ou jeton OIDC : l'un et l'autre voyagent en Authorization: Bearer.
                Map.of("bearer", Map.of("httpAuthSecurityScheme", Map.of("scheme", "Bearer"))),
                List.of(Map.of("schemes", Map.of("bearer", Map.of("list", List.of()))))).validated();
    }

    /**
     * Les vues A2UI (phase 3 de {@code docs/A2UI-ROADMAP.md}) ne partent vers un pair que si
     * {@code kex.ui.a2ui.enabled} est vrai et que le pair les demande, tour par tour.
     */
    public void views(boolean enabled) {
        this.views = enabled;
    }

    /** Non requise : un client qui l'ignore reçoit le texte seul, comme avant. */
    private List<A2aAgentCard.Extension> extensions() {
        if (!views) return List.of();
        return List.of(new A2aAgentCard.Extension(A2ui.A2A_EXTENSION,
                "Vues A2UI 1.0 des résultats d'outils, composées par du code et jamais par le modèle ; "
                        + "envoyées seulement si le message annonce les deux catalogues.",
                false, Map.of("supportedCatalogIds", A2ui.CATALOGS, "acceptsInlineCatalogs", false)));
    }

    /**
     * Les compétences publiées suivent ce que l'agent peut lire. Sans outil autorisé
     * ({@code read-only-tools} vide, le défaut), il ne fait que converser : annoncer un diagnostic
     * appuyé sur des preuves observables promettait ce qu'aucune requête entrante ne pouvait obtenir.
     */
    private List<A2aAgentCard.Skill> skills() {
        if (serverProperties.readOnlyTools().isEmpty()) {
            return List.of(new A2aAgentCard.Skill("kex-conversation", "Conversation (sans accès aux outils)",
                    "Réponses fondées sur les connaissances de l'agent seules : aucun outil n'est ouvert aux "
                            + "requêtes A2A sur cette instance, aucune mesure n'est donc lue.",
                    List.of("conversation", "read-only"), List.of()));
        }
        return List.of(
                new A2aAgentCard.Skill("kex-diagnose", "Diagnostic opérationnel (lecture seule)",
                        "Analyse des symptômes et preuves observables sans action mutante.",
                        List.of("kafka", "diagnostic", "read-only"), List.of()),
                new A2aAgentCard.Skill("kex-supervision-overview", "Synthèse de supervision",
                        "Restitution de l'état de supervision, alertes et limites connues.",
                        List.of("supervision", "read-only"), List.of()));
    }

    /**
     * Exécute {@code message/send} en lecture seule après contrôle anti-boucles.
     *
     * <p>L'exécution reste dans le thread de la requête (le contexte de sécurité et l'accès à la base
     * documentaire en dépendent) ; une annulation l'interrompt et, surtout, la fin de l'exécution ne
     * peut plus remplacer l'état {@code CANCELED} qu'elle a posé.
     */
    public A2aTask handleMessageSend(String tenant, String actor, String message, String contextId,
                                     String hopCountHeader, String maxDepthHeader, String visitedHeader) {
        return handleMessageSend(tenant, actor, message, contextId, hopCountHeader, maxDepthHeader, visitedHeader, false);
    }

    /**
     * @param withViews le client a annoncé les catalogues A2UI de Kex pour ce tour : les vues des
     *                  résultats d'outils sont jointes comme artefacts {@code application/a2ui+json}
     */
    public A2aTask handleMessageSend(String tenant, String actor, String message, String contextId,
                                     String hopCountHeader, String maxDepthHeader, String visitedHeader,
                                     boolean withViews) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Le message A2A ne peut pas être vide");
        }
        verifyInboundDelegation(hopCountHeader, maxDepthHeader, visitedHeader);

        String taskId = UUID.randomUUID().toString();
        String effectiveContextId = contextIdOf(contextId);
        String startedAt = clock.instant().toString();
        taskStore.create(tenant, new A2aTask(taskId, effectiveContextId, A2aTaskState.TASK_STATE_WORKING,
                "Traitement en cours", List.of(), startedAt, clientProperties.selfAgentId()));

        RunningTask run = RunningTask.onThread(Thread.currentThread());
        running.put(key(tenant, taskId), run);
        long startNanos = System.nanoTime();
        try {
            // Exécution strictement en lecture seule : aucun appel mutant ne part sans validation humaine.
            AgentAnswer answer = agentService.askReadOnly(tenant, effectiveContextId, message,
                    serverProperties.readOnlyTools());
            String content = answer.content() == null ? "" : answer.content();
            String conversation = answer.conversationId() != null ? answer.conversationId() : effectiveContextId;
            List<A2aTask.Artifact> attached = withViews ? viewArtifacts(taskId, answer.surfaces()) : List.of();
            A2aTask kept = taskStore.complete(tenant, outcome(taskId, conversation, content,
                    AgentService.isTruncated(answer.finishReason()), attached));
            supervision.auditAction(actor, "Tâche A2A " + label(kept) + " (message/send)", "Tâche " + taskId);
            metrics.recordServerRequest("message/send", kept.state() == A2aTaskState.TASK_STATE_COMPLETED ? "ok" : "error",
                    (System.nanoTime() - startNanos) / 1_000_000);
            return kept;
        }
        catch (RuntimeException ex) {
            A2aTask kept = taskStore.complete(tenant, new A2aTask(taskId, effectiveContextId,
                    A2aTaskState.TASK_STATE_FAILED, "Traitement A2A interrompu", List.of(), clock.instant().toString(),
                    clientProperties.selfAgentId()));
            supervision.auditAction(actor, "Tâche A2A " + label(kept) + " (message/send)", "Tâche " + taskId);
            metrics.recordServerRequest("message/send", "error", (System.nanoTime() - startNanos) / 1_000_000);
            return kept;
        }
        finally {
            running.remove(key(tenant, taskId));
            run.finish();
        }
    }

    /** Lit une tâche ; une tâche active au-delà de {@code task-timeout} est déclarée interrompue. */
    public Optional<A2aTask> getTask(String tenant, String taskId) {
        return taskStore.find(tenant, taskId).map(task -> expireIfStale(tenant, task));
    }

    /**
     * Exécute {@code message/stream} en lecture seule et émet les statuts et fragments au fil de
     * l'eau. Une annulation coupe le flux du modèle et le termine en {@code CANCELED} ; un client qui
     * se déconnecte annule la tâche, puisque son exécution s'arrête avec la connexion.
     */
    public Flux<A2aStreamEvent> handleMessageStream(String tenant, String actor, String message, String contextId,
                                                    String hopCountHeader, String maxDepthHeader, String visitedHeader) {
        return handleMessageStream(tenant, actor, message, contextId, hopCountHeader, maxDepthHeader, visitedHeader,
                false);
    }

    /** @param withViews comme pour {@code message/send} ; chaque vue part dès que son outil a répondu. */
    public Flux<A2aStreamEvent> handleMessageStream(String tenant, String actor, String message, String contextId,
                                                    String hopCountHeader, String maxDepthHeader, String visitedHeader,
                                                    boolean withViews) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Le message A2A ne peut pas être vide");
        }
        verifyInboundDelegation(hopCountHeader, maxDepthHeader, visitedHeader);

        String taskId = UUID.randomUUID().toString();
        String effectiveContextId = contextIdOf(contextId);
        String startedAt = clock.instant().toString();
        taskStore.create(tenant, new A2aTask(taskId, effectiveContextId, A2aTaskState.TASK_STATE_WORKING,
                "Traitement en cours", List.of(), startedAt, clientProperties.selfAgentId()));

        AgentStream stream = agentService.streamReadOnly(tenant, effectiveContextId, message,
                serverProperties.readOnlyTools());
        String finalContextId = stream.conversationId() != null ? stream.conversationId() : effectiveContextId;
        StringBuilder accumulated = new StringBuilder();
        List<A2aTask.Artifact> attached = new java.util.concurrent.CopyOnWriteArrayList<>();
        AtomicReference<String> finishReason = new AtomicReference<>();
        RunningTask run = RunningTask.streaming();

        A2aStreamEvent startEvent = new A2aStreamEvent(taskId, A2aTaskState.TASK_STATE_WORKING,
                "", false, startedAt, clientProperties.selfAgentId(), finalContextId);

        Flux<A2aStreamEvent> chunks = stream.events()
                .takeUntilOther(run.canceled())
                .<A2aStreamEvent>handle((event, sink) -> {
                    if (event instanceof AgentEvent.Metadata metadata) {
                        finishReason.set(metadata.finishReason());
                    }
                    else if (event instanceof AgentEvent.Surface surface && withViews && views) {
                        A2aTask.Artifact view = viewArtifact(taskId, attached.size(), surface);
                        attached.add(view);
                        sink.next(new A2aStreamEvent(taskId, A2aTaskState.TASK_STATE_WORKING, "", false,
                                clock.instant().toString(), clientProperties.selfAgentId(), finalContextId, view));
                    }
                    else if (event instanceof AgentEvent.Token token && token.text() != null && !token.text().isEmpty()) {
                        accumulated.append(token.text());
                        sink.next(new A2aStreamEvent(taskId, A2aTaskState.TASK_STATE_WORKING,
                                token.text(), false, clock.instant().toString(), clientProperties.selfAgentId(),
                                finalContextId));
                    }
                });

        Flux<A2aStreamEvent> completion = Flux.defer(() -> {
            A2aTask kept = taskStore.complete(tenant, outcome(taskId, finalContextId, accumulated.toString(),
                    AgentService.isTruncated(finishReason.get()), List.copyOf(attached)));
            supervision.auditAction(actor, "Tâche A2A " + label(kept) + " (message/stream)", "Tâche " + taskId);
            return Flux.just(finalEvent(kept));
        });

        return Flux.concat(Flux.just(startEvent), chunks, completion)
                .onErrorResume(RuntimeException.class, ex -> {
                    A2aTask kept = taskStore.complete(tenant, new A2aTask(taskId, finalContextId,
                            A2aTaskState.TASK_STATE_FAILED, "Traitement A2A interrompu", List.of(),
                            clock.instant().toString(), clientProperties.selfAgentId()));
                    supervision.auditAction(actor, "Tâche A2A " + label(kept) + " (message/stream)", "Tâche " + taskId);
                    return Flux.just(finalEvent(kept));
                })
                // L'exécution s'arrête avec la connexion : la tâche ne resterait sinon WORKING pour toujours.
                .doOnCancel(() -> taskStore.cancel(tenant, taskId, clock.instant().toString(),
                        "Flux interrompu par le client"))
                .doOnSubscribe(ignored -> running.put(key(tenant, taskId), run))
                .doFinally(ignored -> {
                    running.remove(key(tenant, taskId));
                    run.finish();
                });
    }

    /**
     * {@code tasks/resubscribe} : l'état courant, puis chaque changement d'état jusqu'à l'état
     * terminal, relu dans le dépôt (donc aussi pour une tâche lancée par {@code message/send} ou par
     * une autre réplique). Les fragments de texte d'un flux en cours ne sont pas rejoués : le client
     * reçoit les transitions et, à la fin, le message de statut.
     */
    public Optional<Flux<A2aStreamEvent>> resubscribeTask(String tenant, String taskId) {
        Optional<A2aTask> first = getTask(tenant, taskId);
        if (first.isEmpty()) return Optional.empty();
        if (first.get().state().isTerminal()) return Optional.of(Flux.just(snapshot(first.get())));
        Flux<A2aTask> polled = Flux.interval(resubscribePoll)
                .map(tick -> getTask(tenant, taskId))
                .takeWhile(Optional::isPresent)
                .map(Optional::get);
        return Optional.of(Flux.concat(Flux.just(first.get()), polled)
                .distinctUntilChanged(task -> task.state().name() + '\0' + task.observedAt())
                .takeUntil(task -> task.state().isTerminal())
                .map(this::snapshot)
                .take(serverProperties.taskTimeout()));
    }

    public Optional<A2aTask> cancelTask(String tenant, String actor, String taskId) {
        Optional<A2aTask> canceled = taskStore.cancel(tenant, taskId, clock.instant().toString(),
                "Tâche annulée à la demande du client");
        // L'état d'abord, l'interruption ensuite : l'exécution interrompue trouve la tâche déjà
        // annulée et ne peut plus la terminer autrement.
        RunningTask run = running.get(key(tenant, taskId));
        if (run != null) run.cancel();
        canceled.ifPresent(t -> supervision.auditAction(actor, "Annulation tâche A2A", "Tâche " + t.id()));
        return canceled;
    }

    void resubscribePoll(Duration interval) {
        this.resubscribePoll = interval;
    }

    /**
     * Une vue par artefact, sans ses boutons : un pair A2A ne peut pas les renvoyer à la console, et
     * un bouton qu'aucun clic n'honore serait une promesse fausse. Désactivé côté serveur, rien.
     */
    private List<A2aTask.Artifact> viewArtifacts(String taskId, List<AgentEvent.Surface> surfaces) {
        if (!views) return List.of();
        List<A2aTask.Artifact> artifacts = new java.util.ArrayList<>();
        for (AgentEvent.Surface surface : surfaces) {
            artifacts.add(viewArtifact(taskId, artifacts.size(), surface));
        }
        return artifacts;
    }

    private static A2aTask.Artifact viewArtifact(String taskId, int index, AgentEvent.Surface surface) {
        try {
            return new A2aTask.Artifact("ui-" + taskId + "-" + index, "view:" + surface.tool(), A2ui.MEDIA_TYPE,
                    VIEW_JSON.writeValueAsString(A2ui.withoutActions(surface.messages())));
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("Vue A2UI non sérialisable", ex);
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper VIEW_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    private A2aTask outcome(String taskId, String contextId, String content, boolean truncated,
                            List<A2aTask.Artifact> views) {
        List<A2aTask.Artifact> artifacts = new java.util.ArrayList<>();
        artifacts.add(new A2aTask.Artifact("art-" + taskId, "response", "text/markdown", content));
        artifacts.addAll(views);
        if (truncated) {
            // Une réponse coupée au plafond de jetons n'est pas une réponse complète : la déclarer
            // COMPLETED la ferait passer pour entière. Le texte partiel reste joint.
            return new A2aTask(taskId, contextId, A2aTaskState.TASK_STATE_FAILED,
                    "Réponse coupée au plafond de jetons : le contenu joint est partiel", artifacts,
                    clock.instant().toString(), clientProperties.selfAgentId());
        }
        return new A2aTask(taskId, contextId, A2aTaskState.TASK_STATE_COMPLETED, content, artifacts,
                clock.instant().toString(), clientProperties.selfAgentId());
    }

    private A2aStreamEvent finalEvent(A2aTask task) {
        String message = task.state() == A2aTaskState.TASK_STATE_COMPLETED ? "" : task.statusMessage();
        return new A2aStreamEvent(task.id(), task.state(), message, true, task.observedAt(),
                clientProperties.selfAgentId(), task.contextId());
    }

    private A2aStreamEvent snapshot(A2aTask task) {
        return new A2aStreamEvent(task.id(), task.state(), task.statusMessage(), task.state().isTerminal(),
                task.observedAt(), task.remoteAgentId(), task.contextId());
    }

    private A2aTask expireIfStale(String tenant, A2aTask task) {
        if (task.state().isTerminal()) return task;
        Instant since;
        try {
            since = Instant.parse(task.observedAt());
        }
        catch (RuntimeException ex) {
            return task;
        }
        if (!clock.instant().isAfter(since.plus(serverProperties.taskTimeout()))) return task;
        return taskStore.complete(tenant, new A2aTask(task.id(), task.contextId(), A2aTaskState.TASK_STATE_FAILED,
                "Tâche interrompue : aucune fin reçue dans le délai (" + serverProperties.taskTimeout() + ")",
                task.artifacts(), clock.instant().toString(), task.remoteAgentId()));
    }

    private static String contextIdOf(String contextId) {
        if (contextId == null || contextId.isBlank()) return UUID.randomUUID().toString();
        String trimmed = contextId.trim();
        // Choisi par le client et rangé tel quel (conversation, base) : borné en longueur et en alphabet.
        if (trimmed.length() > 128 || !trimmed.matches("[A-Za-z0-9._:-]+")) {
            throw new IllegalArgumentException("contextId invalide : 128 caractères au plus, lettres, chiffres et . _ : -");
        }
        return trimmed;
    }

    private static String label(A2aTask task) {
        return switch (task.state()) {
            case TASK_STATE_COMPLETED -> "exécutée";
            case TASK_STATE_CANCELED -> "annulée";
            default -> "en échec";
        };
    }

    private static String key(String tenant, String taskId) {
        return tenant + '\0' + taskId;
    }

    /** Ce qui permet d'arrêter une exécution locale : le thread d'un appel bloquant, ou le signal d'un flux. */
    static final class RunningTask {
        private final Thread thread;
        private final Sinks.One<Void> cancelSignal = Sinks.one();
        private boolean done;

        private RunningTask(Thread thread) {
            this.thread = thread;
        }

        static RunningTask onThread(Thread thread) {
            return new RunningTask(thread);
        }

        static RunningTask streaming() {
            return new RunningTask(null);
        }

        Mono<Void> canceled() {
            return cancelSignal.asMono();
        }

        synchronized void cancel() {
            if (done) return;
            cancelSignal.tryEmitEmpty();
            if (thread != null) thread.interrupt();
        }

        /** Après ceci, plus d'interruption ; celle qui serait arrivée avant est effacée du thread de requête. */
        synchronized void finish() {
            done = true;
            if (thread != null && thread == Thread.currentThread()) Thread.interrupted();
        }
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
