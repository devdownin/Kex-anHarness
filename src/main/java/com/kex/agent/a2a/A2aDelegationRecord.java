// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

import com.kex.agent.execution.DurableTask;
import com.kex.agent.harness.UntrustedText;

/**
 * Enregistrement durable d'une délégation A2A sortante, isolé par locataire ({@code owner}) et
 * protégé contre les doubles soumissions par {@code idempotencyKey}.
 */
public record A2aDelegationRecord(
        String id,
        String owner,
        String actor,
        String idempotencyKey,
        String agentId,
        String remoteTaskId,
        String contextId,
        String workspaceRequestId,
        String durableTaskId,
        A2aTaskState state,
        String inputMessage,
        String statusMessage,
        List<A2aTask.Artifact> artifacts,
        String evidenceHash,
        A2aDelegationContext delegationContext,
        Instant expiresAt,
        long revision,
        Instant createdAt,
        Instant updatedAt) {

    public A2aDelegationRecord {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Identifiant de délégation requis");
        if (owner == null || owner.isBlank()) throw new IllegalArgumentException("Locataire requis");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Clé d'idempotence requise");
        }
        if (agentId == null || agentId.isBlank()) throw new IllegalArgumentException("Identifiant d'agent requis");
        actor = (actor == null || actor.isBlank()) ? owner : actor;
        state = state == null ? A2aTaskState.TASK_STATE_UNSPECIFIED : state;
        inputMessage = inputMessage == null ? "" : inputMessage;
        statusMessage = statusMessage == null ? "" : statusMessage;
        artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
        createdAt = createdAt == null ? Instant.now() : createdAt;
        updatedAt = updatedAt == null ? createdAt : updatedAt;
    }

    public String kexStatus() {
        return state.toKexStatus();
    }

    /** Enveloppe le résultat distant comme contenu non fiable avant toute réinjection LLM. */
    public String wrappedUntrustedContent() {
        StringBuilder content = new StringBuilder();
        if (!statusMessage.isBlank()) content.append(statusMessage);
        String joined = artifacts.stream()
                .filter(a -> a.text() != null && !a.text().isBlank())
                .map(a -> (a.name() != null && !a.name().isBlank() ? "[" + a.name() + "] " : "") + a.text())
                .collect(Collectors.joining("\n\n"));
        if (!joined.isBlank()) {
            if (!content.isEmpty()) content.append("\n\n");
            content.append(joined);
        }
        return UntrustedText.wrap("a2a:" + agentId, content.toString());
    }

    /** Traduit cette délégation en résultat d'étape {@link DurableTask.StepResult} (prêt pour Lot E). */
    public DurableTask.StepResult toStepResult(String stepId) {
        DurableTask.StepStatus stepStatus = switch (state) {
            case TASK_STATE_SUBMITTED, TASK_STATE_WORKING -> DurableTask.StepStatus.RUNNING;
            case TASK_STATE_COMPLETED -> DurableTask.StepStatus.COMPLETED;
            case TASK_STATE_FAILED, TASK_STATE_REJECTED -> DurableTask.StepStatus.FAILED;
            case TASK_STATE_INPUT_REQUIRED, TASK_STATE_AUTH_REQUIRED,
                    TASK_STATE_CANCELED, TASK_STATE_UNSPECIFIED -> DurableTask.StepStatus.UNKNOWN;
        };
        return new DurableTask.StepResult(
                stepId,
                stepStatus,
                wrappedUntrustedContent(),
                evidenceHash,
                updatedAt,
                "A2A " + agentId + " (" + state.name() + ")"
                        + (remoteTaskId != null && !remoteTaskId.isBlank() ? " task=" + remoteTaskId : ""));
    }

    public static String computeEvidenceHash(A2aTaskState state, String statusMessage, List<A2aTask.Artifact> artifacts) {
        StringBuilder payload = new StringBuilder();
        payload.append(state == null ? "" : state.name()).append('|')
                .append(statusMessage == null ? "" : statusMessage);
        if (artifacts != null) {
            for (A2aTask.Artifact art : artifacts) {
                payload.append('|').append(art.artifactId()).append(':').append(art.text());
            }
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(payload.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
    }
}
