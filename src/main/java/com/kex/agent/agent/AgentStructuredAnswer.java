// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.agent;

import java.util.List;
import java.util.Map;

import com.kex.agent.config.RoutingDecision;

/** Mêmes métadonnées que {@link AgentAnswer}, pour la même raison. */
public record AgentStructuredAnswer(String conversationId, Map<String, Object> content,
                                    List<AgentEvent.ToolCall> tools, AgentUsage usage,
                                    String finishReason, List<com.kex.agent.knowledge.KnowledgeSource> sources,
                                    RoutingDecision routing) {
    public AgentStructuredAnswer(String conversationId, Map<String, Object> content,
            List<AgentEvent.ToolCall> tools, AgentUsage usage, String finishReason) {
        this(conversationId, content, tools, usage, finishReason, List.of(), null);
    }
    public AgentStructuredAnswer(String conversationId, Map<String, Object> content,
            List<AgentEvent.ToolCall> tools, AgentUsage usage, String finishReason,
            List<com.kex.agent.knowledge.KnowledgeSource> sources) {
        this(conversationId, content, tools, usage, finishReason, sources, null);
    }
    public AgentStructuredAnswer { sources = sources == null ? List.of() : List.copyOf(sources); }
}
