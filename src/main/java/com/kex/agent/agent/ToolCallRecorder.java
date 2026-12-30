// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import org.springframework.ai.chat.model.ToolContext;
import reactor.core.publisher.Sinks;

/**
 * Collecte les outils exécutés pendant un échange. Transporté par le
 * {@code ToolContext} de la
 * requête plutôt que par un ThreadLocal : la boucle d'outils du chemin en flux
 * s'exécute sur des
 * threads Reactor, où un ThreadLocal ne suit pas.
 */
public final class ToolCallRecorder {

    /**
     * Clé dans le ToolContext. Le préfixe {@code kex.} est filtré avant l'envoi au
     * serveur MCP.
     */
    public static final String CONTEXT_KEY = "kex.tool-recorder";

    /** L'espace de la conversation, posé par {@link AgentService} dans le contexte des outils. */
    private static final String OWNER_KEY = "kex.owner";

    static final long PROGRESS_PERIOD_MILLIS = 250;
    static final int MAX_PROGRESS_MESSAGE = 200;

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ToolCallRecorder.class);

    private final List<AgentEvent.ToolCall> calls = new CopyOnWriteArrayList<>();
    private final List<AgentEvent.Surface> views = new CopyOnWriteArrayList<>();
    private final Sinks.Many<AgentEvent> sink;
    private final com.kex.agent.harness.ToolBudgetReminder reminder;
    private final SurfaceComposer surfaces;
    private final com.kex.agent.harness.RepeatedToolCalls repeated = new com.kex.agent.harness.RepeatedToolCalls();

    public ToolCallRecorder(Sinks.Many<AgentEvent> sink) {
        this(sink, null);
    }

    public ToolCallRecorder(Sinks.Many<AgentEvent> sink, com.kex.agent.harness.ToolBudgetReminder reminder) {
        this(sink, reminder, null);
    }

    /**
     * @param surfaces met en forme le résultat d'un outil en vue A2UI ; {@code null} quand la
     *                 fonction est éteinte. Sans flux ({@code sink} nul), aucune vue n'est composée :
     *                 il n'y aurait personne pour la recevoir.
     */
    public ToolCallRecorder(Sinks.Many<AgentEvent> sink, com.kex.agent.harness.ToolBudgetReminder reminder,
                            SurfaceComposer surfaces) {
        this.sink = sink;
        this.reminder = reminder;
        this.surfaces = surfaces;
    }

    public ToolCallRecorder() {
        this(null, null);
    }

    public void start(String tool) {
        if (sink != null && tool != null && !tool.isBlank()) {
            emit(new AgentEvent.ToolStart(tool));
        }
    }

    /**
     * L'avancement arrive sur le thread du client MCP pendant que l'outil tourne sur le sien : émis
     * ensemble sans verrou, l'un des deux événements serait refusé par le flux, et ce pourrait être le
     * résultat de l'outil.
     */
    private void emit(AgentEvent event) {
        synchronized (sink) {
            sink.tryEmitNext(event);
        }
    }

    /**
     * Ce qui relaie l'avancement d'un appel vers le flux, ou {@code null} quand personne ne l'écoute : on
     * ne demande alors rien au serveur. Un serveur bavard ne relaie qu'une étape par {@link #PROGRESS_PERIOD_MILLIS},
     * la dernière étape annoncée passant toujours.
     *
     * @param screen contrôle et masque le texte du serveur ; {@code null} en retour, et l'étape est tue
     */
    public static java.util.function.Consumer<com.kex.agent.mcp.ToolProgress.Update> progress(ToolContext toolContext,
            String tool, java.util.function.UnaryOperator<String> screen) {
        ToolCallRecorder recorder = toolContext == null ? null : from(toolContext.getContext().get(CONTEXT_KEY));
        if (recorder == null || recorder.sink == null) return null;
        var last = new java.util.concurrent.atomic.AtomicLong(System.nanoTime() - PROGRESS_PERIOD_MILLIS * 1_000_000);
        return update -> {
            long now = System.nanoTime();
            long previous = last.get();
            boolean finished = update.total() != null && update.progress() >= update.total();
            if (!finished && now - previous < PROGRESS_PERIOD_MILLIS * 1_000_000) return;
            if (!last.compareAndSet(previous, now)) return;
            String message = update.message() == null || update.message().isBlank() ? null : screen.apply(update.message().strip());
            if (message != null && message.length() > MAX_PROGRESS_MESSAGE) {
                message = message.substring(0, MAX_PROGRESS_MESSAGE) + "…";
            }
            recorder.emit(new AgentEvent.ToolProgress(tool, update.progress(), update.total(), message));
        };
    }

    public void record(String tool, long durationMillis, boolean failed) {
        record(tool, durationMillis, failed, null, null, null, null);
    }

    private void record(String tool, long durationMillis, boolean failed, Object result, Object complete, String input,
                        String owner) {
        ToolResultSignals signals = ToolResultSignals.from(result);
        AgentEvent.ToolCall call = new AgentEvent.ToolCall(tool, durationMillis, failed,
                java.time.Instant.now().toString(), ToolResultEvidence.sanitize(result), signals.stopReason(),
                signals.measured());
        calls.add(call);
        if (sink != null) {
            emit(call);
        }
        if (!failed) {
            // Gardée aussi sans flux : le chemin bloquant (chat, SendMessage A2A) rend ses vues avec la réponse.
            surface(tool, input, complete, owner).ifPresent(view -> {
                views.add(view);
                if (sink != null) emit(view);
            });
        }
    }

    /**
     * Une vue qui échoue à se composer n'est qu'une vue en moins : la réponse texte reste entière, et
     * l'échange ne doit pas tomber pour un défaut de mise en forme.
     */
    private java.util.Optional<AgentEvent.Surface> surface(String tool, String input, Object result, String owner) {
        if (surfaces == null || !(result instanceof String text)) {
            return java.util.Optional.empty();
        }
        try {
            return surfaces.compose(new SurfaceComposer.ToolOutcome(tool, input, text, owner));
        }
        catch (RuntimeException ex) {
            LOG.warn("Vue A2UI non composée pour {} : {}", tool, ex.toString());
            return java.util.Optional.empty();
        }
    }

    public List<AgentEvent.ToolCall> calls() {
        return List.copyOf(calls);
    }

    /** Les vues A2UI composées pendant l'échange, dans l'ordre des outils ; vide sans composeur. */
    public List<AgentEvent.Surface> surfaces() {
        return List.copyOf(views);
    }

    public static ToolCallRecorder from(Object candidate) {
        return candidate instanceof ToolCallRecorder recorder ? recorder : null;
    }

    /**
     * Chronomètre et enregistre un appel d'outil dans le collecteur porté par
     * {@code toolContext},
     * quand il y en a un. Partagé entre le wrapper des outils MCP et les outils
     * locaux (mémoire) :
     * sans lui, deux implémentations du même chronométrage dériveraient l'une de
     * l'autre.
     */
    public static <T> T timed(ToolContext toolContext, String tool, Supplier<T> call) {
        return timed(toolContext, tool, null, call);
    }

    /**
     * Même chronométrage, avec les arguments de l'appel : la vue A2UI de son résultat peut alors
     * proposer de le relancer à l'identique.
     */
    public static <T> T timed(ToolContext toolContext, String tool, String input, Supplier<T> call) {
        return timed(toolContext, tool, input, call, null);
    }

    /**
     * Même chronométrage, pour un résultat que l'appel coupe avant de le rendre au modèle : la vue se
     * compose sur {@code complete}, déjà contrôlé et masqué. Coupé, le JSON ne se lit plus, et une vue
     * disparaissait précisément quand le résultat était trop long pour se lire autrement.
     *
     * @param complete le texte entier, lu une fois l'appel réussi ; {@code null} et la vue lit le
     *                 résultat rendu
     */
    public static <T> T timed(ToolContext toolContext, String tool, String input, Supplier<T> call,
                              Supplier<String> complete) {
        AgentExecution execution = toolContext == null
                || !(toolContext.getContext().get(AgentExecution.CONTEXT_KEY) instanceof AgentExecution active)
                ? null : active;
        if (execution == null) {
            return recorded(toolContext, tool, input, call, complete);
        }
        execution.toolStarted();
        try {
            return recorded(toolContext, tool, input, call, complete);
        } finally {
            execution.toolFinished();
        }
    }

    private static <T> T recorded(ToolContext toolContext, String tool, String input, Supplier<T> call,
                                  Supplier<String> complete) {
        ToolCallRecorder recorder = toolContext == null ? null
                : from(toolContext.getContext().get(CONTEXT_KEY));
        if (recorder == null) {
            return call.get();
        }
        java.util.Optional<String> refusal = recorder.repeated.refusal(tool, input);
        if (refusal.isPresent()) {
            LOG.info("Boucle d'outil coupée : {} répété à l'identique", tool);
            @SuppressWarnings("unchecked") // seul un résultat texte est compté, donc seul un outil texte arrive ici
            T notice = (T) refusal.get();
            return notice;
        }
        recorder.start(tool);
        long start = System.nanoTime();
        boolean failed = true;
        T result = null;
        try {
            result = call.get();
            failed = false;
        } finally {
            Object owner = toolContext.getContext().get(OWNER_KEY);
            recorder.record(tool, (System.nanoTime() - start) / 1_000_000, failed, result,
                    failed || complete == null ? result : complete.get(), input,
                    owner instanceof String name ? name : null);
        }
        @SuppressWarnings("unchecked")
        T enriched = (T) recorder.withNotices(tool, input, result);
        return enriched;
    }

    private Object withNotices(String tool, String input, Object result) {
        if (!(result instanceof String text)) {
            return result;
        }
        String noted = repeated.completed(tool, input, text).map(notice -> text + "\n\n" + notice).orElse(text);
        return reminder == null ? noted
                : reminder.check(calls.size()).map(notice -> noted + "\n\n" + notice).orElse(noted);
    }

    @Override
    public boolean equals(Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(System.identityHashCode(this));
    }
}
