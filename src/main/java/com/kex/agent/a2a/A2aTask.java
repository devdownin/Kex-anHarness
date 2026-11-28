// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.util.List;
import java.util.stream.Collectors;

import com.kex.agent.harness.UntrustedText;

/** Résultat d'une tâche A2A distante, horodaté et prêt à être enveloppé comme contenu non fiable. */
public record A2aTask(
        String id,
        String contextId,
        A2aTaskState state,
        String statusMessage,
        List<Artifact> artifacts,
        String observedAt,
        String remoteAgentId) {

    public A2aTask {
        state = state == null ? A2aTaskState.TASK_STATE_UNSPECIFIED : state;
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
    }

    /**
     * Enveloppe le texte restitué par l'agent distant dans {@link UntrustedText} afin qu'aucune
     * instruction injectée dans un artefact distant ne soit traitée comme une directive système.
     */
    public String wrappedUntrustedContent() {
        StringBuilder content = new StringBuilder();
        if (statusMessage != null && !statusMessage.isBlank()) {
            content.append(statusMessage);
        }
        String joinedArtifacts = artifacts.stream()
                .filter(a -> a.text() != null && !a.text().isBlank())
                .map(a -> (a.name() != null && !a.name().isBlank() ? "[" + a.name() + "] " : "") + a.text())
                .collect(Collectors.joining("\n\n"));
        if (!joinedArtifacts.isBlank()) {
            if (!content.isEmpty()) content.append("\n\n");
            content.append(joinedArtifacts);
        }
        return UntrustedText.wrap("a2a:" + (remoteAgentId == null ? "unknown" : remoteAgentId),
                content.toString());
    }

    public record Artifact(String artifactId, String name, String mediaType, String text) {
    }
}
