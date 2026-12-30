// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Garde partagée avec les outils pour qu'un échange expiré ne déclenche plus d'effet. */
public final class AgentExecution {

    public static final String CONTEXT_KEY = "kex.execution";

    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicInteger toolsRunning = new java.util.concurrent.atomic.AtomicInteger();
    private final AtomicReference<com.kex.agent.config.RoutingDecision> routingDecision = new AtomicReference<>();
    private final AtomicReference<java.util.List<AgentEvent.UnavailableServer>> unavailable =
            new AtomicReference<>(java.util.List.of());
    private final ModelUsageMeter modelUsage = new ModelUsageMeter();
    private final AgentExecution parent;
    private final long deadline;

    public AgentExecution() { this(null, Long.MAX_VALUE); }
    private AgentExecution(AgentExecution parent, long deadline) {
        this.parent = parent; this.deadline = deadline;
    }
    /** Rempli par {@code BudgetedChatModel}, à chaque appel au modèle de cet échange. */
    public ModelUsageMeter modelUsage() {
        return modelUsage;
    }
    public AtomicReference<com.kex.agent.config.RoutingDecision> routingDecision() {
        return routingDecision;
    }
    /** Les serveurs MCP absents quand la demande a été composée. */
    AtomicReference<java.util.List<AgentEvent.UnavailableServer>> unavailable() {
        return unavailable;
    }
    public AgentExecution child(java.time.Duration timeout) {
        return new AgentExecution(this, System.nanoTime() + timeout.toNanos());
    }

    /** Un outil commence ou finit : le plafond qui tombe entre les deux est imputé à l'outil. */
    public void toolStarted() {
        toolsRunning.incrementAndGet();
        if (parent != null) parent.toolStarted();
    }

    public void toolFinished() {
        toolsRunning.decrementAndGet();
        if (parent != null) parent.toolFinished();
    }

    public boolean toolRunning() {
        return toolsRunning.get() > 0;
    }

    public void cancel() {
        cancelled.set(true);
    }

    public void ensureActive() {
        if (parent != null) parent.ensureActive();
        if (cancelled.get() || Thread.currentThread().isInterrupted()
                || deadline != Long.MAX_VALUE && System.nanoTime() - deadline >= 0) {
            throw new CancellationException("Échange annulé");
        }
    }

    public static void ensureActive(org.springframework.ai.chat.model.ToolContext context) {
        Object execution = context == null ? null : context.getContext().get(CONTEXT_KEY);
        if (execution instanceof AgentExecution active) {
            active.ensureActive();
        }
    }
}
