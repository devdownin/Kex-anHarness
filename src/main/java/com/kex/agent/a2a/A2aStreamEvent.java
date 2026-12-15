// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

/**
 * Événement unitaire d'un flux SSE A2A v1.0.1 ({@code message/stream} ou {@code tasks/resubscribe}).
 */
public record A2aStreamEvent(
        String taskId,
        A2aTaskState state,
        String chunk,
        boolean terminal,
        String observedAt,
        String remoteAgentId,
        String contextId,
        A2aTask.Artifact view) {

    public A2aStreamEvent {
        taskId = taskId == null ? "" : taskId;
        state = state == null ? A2aTaskState.TASK_STATE_UNSPECIFIED : state;
        chunk = chunk == null ? "" : chunk;
        observedAt = observedAt == null ? "" : observedAt;
        remoteAgentId = remoteAgentId == null ? "" : remoteAgentId;
        contextId = contextId == null ? "" : contextId;
    }

    public A2aStreamEvent(String taskId, A2aTaskState state, String chunk, boolean terminal, String observedAt,
                          String remoteAgentId, String contextId) {
        this(taskId, state, chunk, terminal, observedAt, remoteAgentId, contextId, null);
    }

    /** Une vue A2UI à transmettre telle quelle, entre deux fragments de texte. */
    public boolean carriesView() {
        return view != null;
    }

    public A2aStreamEvent(String taskId, A2aTaskState state, String chunk, boolean terminal, String observedAt,
                          String remoteAgentId) {
        this(taskId, state, chunk, terminal, observedAt, remoteAgentId, "");
    }
}
