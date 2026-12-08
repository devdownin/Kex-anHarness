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

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(ToolCallRecorder.class);

    private final List<AgentEvent.ToolCall> calls = new CopyOnWriteArrayList<>();
    private final Sinks.Many<AgentEvent> sink;
    private final com.kex.agent.harness.ToolBudgetReminder reminder;
    private final SurfaceComposer surfaces;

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
            sink.tryEmitNext(new AgentEvent.ToolStart(tool));
        }
    }

    public void record(String tool, long durationMillis, boolean failed) {
        record(tool, durationMillis, failed, null);
    }

    private void record(String tool, long durationMillis, boolean failed, Object result) {
        ToolResultSignals signals = ToolResultSignals.from(result);
        AgentEvent.ToolCall call = new AgentEvent.ToolCall(tool, durationMillis, failed,
                java.time.Instant.now().toString(), ToolResultEvidence.sanitize(result), signals.stopReason(),
                signals.measured());
        calls.add(call);
        if (sink != null) {
            sink.tryEmitNext(call);
            if (!failed) {
                surface(tool, result).ifPresent(sink::tryEmitNext);
            }
        }
    }

    /**
     * Une vue qui échoue à se composer n'est qu'une vue en moins : la réponse texte reste entière, et
     * l'échange ne doit pas tomber pour un défaut de mise en forme.
     */
    private java.util.Optional<AgentEvent.Surface> surface(String tool, Object result) {
        if (surfaces == null || !(result instanceof String text)) {
            return java.util.Optional.empty();
        }
        try {
            return surfaces.compose(tool, text);
        }
        catch (RuntimeException ex) {
            LOG.warn("Vue A2UI non composée pour {} : {}", tool, ex.toString());
            return java.util.Optional.empty();
        }
    }

    public List<AgentEvent.ToolCall> calls() {
        return List.copyOf(calls);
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
        AgentExecution execution = toolContext == null
                || !(toolContext.getContext().get(AgentExecution.CONTEXT_KEY) instanceof AgentExecution active)
                ? null : active;
        if (execution == null) {
            return recorded(toolContext, tool, call);
        }
        execution.toolStarted();
        try {
            return recorded(toolContext, tool, call);
        } finally {
            execution.toolFinished();
        }
    }

    private static <T> T recorded(ToolContext toolContext, String tool, Supplier<T> call) {
        ToolCallRecorder recorder = toolContext == null ? null
                : from(toolContext.getContext().get(CONTEXT_KEY));
        if (recorder == null) {
            return call.get();
        }
        recorder.start(tool);
        long start = System.nanoTime();
        boolean failed = true;
        T result = null;
        try {
            result = call.get();
            failed = false;
        } finally {
            recorder.record(tool, (System.nanoTime() - start) / 1_000_000, failed, result);
        }
        @SuppressWarnings("unchecked")
        T enriched = (T) recorder.withBudgetNotice(result);
        return enriched;
    }

    private Object withBudgetNotice(Object result) {
        if (reminder == null || !(result instanceof String text)) {
            return result;
        }
        return reminder.check(calls.size())
                .map(notice -> text + "\n\n" + notice)
                .orElse(text);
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
