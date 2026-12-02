// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import com.kex.agent.supervision.SupervisionService;

/**
 * Cycle de vie unifié des délégations A2A (Phase P1 — Lot D) : checkpoint avant effet,
 * idempotence par locataire, exécution asynchrone bornée, polling, interaction
 * {@code input-required}, expiration et annulation propagée.
 */
public final class A2aTaskLifecycleService {

    private static final Duration DEFAULT_TTL = Duration.ofMinutes(15);
    private static final int DEFAULT_MAX_CONCURRENT = 8;

    private final A2aDelegationRepository repository;
    private final A2aAgentRegistry registry;
    private final A2aClientProperties properties;
    private final SupervisionService supervision;
    private final Clock clock;
    private final Semaphore workers;

    public A2aTaskLifecycleService(A2aDelegationRepository repository,
                                   A2aAgentRegistry registry,
                                   A2aClientProperties properties,
                                   SupervisionService supervision,
                                   Clock clock) {
        this(repository, registry, properties, supervision, clock, DEFAULT_MAX_CONCURRENT);
    }

    A2aTaskLifecycleService(A2aDelegationRepository repository,
                            A2aAgentRegistry registry,
                            A2aClientProperties properties,
                            SupervisionService supervision,
                            Clock clock,
                            int maxConcurrent) {
        this.repository = repository;
        this.registry = registry;
        this.properties = properties;
        this.supervision = supervision;
        this.clock = clock;
        this.workers = new Semaphore(Math.max(1, maxConcurrent));
    }

    public List<A2aDelegationRecord> list(String owner) {
        return repository.list(owner).stream().map(this::applyExpirationIfNeeded).toList();
    }

    public A2aDelegationRecord get(String owner, String id) {
        A2aDelegationRecord found = repository.findById(owner, id)
                .orElseThrow(() -> new UnknownA2aDelegationException(id));
        return applyExpirationIfNeeded(found);
    }

    /**
     * Soumet une délégation A2A de façon idempotente. Si {@code idempotencyKey} existe déjà pour ce
     * locataire, l'enregistrement existant est renvoyé sans nouvel appel réseau.
     */
    public A2aDelegationRecord submit(String owner, String actor, SubmitCommand command) {
        if (owner == null || owner.isBlank()) throw new IllegalArgumentException("Locataire requis");
        if (command == null || command.agentId() == null || command.agentId().isBlank()) {
            throw new IllegalArgumentException("Identifiant d'agent A2A requis");
        }
        if (command.message() == null || command.message().isBlank()) {
            throw new IllegalArgumentException("Le message A2A ne peut pas être vide");
        }
        String idemKey = (command.idempotencyKey() == null || command.idempotencyKey().isBlank())
                ? UUID.randomUUID().toString() : command.idempotencyKey().trim();

        Optional<A2aDelegationRecord> existing = repository.findByIdempotencyKey(owner, idemKey);
        if (existing.isPresent()) {
            return applyExpirationIfNeeded(existing.get());
        }

        // Vérifier l'existence de l'agent avant d'écrire le checkpoint.
        registry.get(command.agentId());

        A2aDelegationContext delegation = command.delegationContext() == null
                ? A2aDelegationContext.root(properties.selfAgentId(), properties.maxDepth())
                : command.delegationContext();
        // Contrôle anti-boucle synchrone avant de persister le checkpoint.
        delegation.nextHop(properties.selfAgentId(), command.agentId());

        Instant now = clock.instant();
        Duration ttl = (command.ttl() == null || command.ttl().isZero() || command.ttl().isNegative())
                ? DEFAULT_TTL : command.ttl();
        String id = UUID.randomUUID().toString();
        String contextId = (command.contextId() == null || command.contextId().isBlank())
                ? UUID.randomUUID().toString() : command.contextId().trim();

        // Checkpoint persisté avant tout effet réseau.
        A2aDelegationRecord submitted = new A2aDelegationRecord(
                id, owner, actor, idemKey, command.agentId(), null, contextId,
                command.workspaceRequestId(), command.durableTaskId(),
                A2aTaskState.TASK_STATE_SUBMITTED, command.message(), "Délégation soumise",
                List.of(), null, delegation, now.plus(ttl), 0, now, now);
        try {
            repository.create(submitted);
        }
        catch (RuntimeException ex) {
            // Deux soumissions de la même clé au même instant : la lecture d'avant n'a rien vu,
            // l'index unique a refusé la seconde. C'est le cas que la clé existe pour couvrir ;
            // la réponse est l'enregistrement gagnant, pas une erreur 500.
            Optional<A2aDelegationRecord> winner = repository.findByIdempotencyKey(owner, idemKey);
            if (winner.isPresent()) return applyExpirationIfNeeded(winner.get());
            throw ex;
        }
        supervision.auditAction(actor, "Délégation A2A soumise vers " + command.agentId(), "ID " + id);

        if (command.async()) {
            if (!workers.tryAcquire()) {
                throw new A2aDelegationConflictException("Nombre maximal de délégations A2A simultanées atteint");
            }
            Thread.ofVirtual().name("kex-a2a-delegation-" + id).start(() -> {
                try {
                    dispatch(submitted, actor);
                }
                finally {
                    workers.release();
                }
            });
            return submitted;
        }
        return dispatch(submitted, actor);
    }

    /** Interroge l'agent distant ({@code tasks/get}) ou bascule en expiration si le délai est dépassé. */
    public A2aDelegationRecord poll(String owner, String id) {
        A2aDelegationRecord current = get(owner, id);
        if (current.state().isTerminal()) return current;
        if (current.remoteTaskId() == null || current.remoteTaskId().isBlank()) return current;

        try {
            A2aTask remote = registry.getTask(current.agentId(), current.remoteTaskId());
            return updateFromRemote(current, remote);
        }
        catch (A2aUnavailableException | A2aProtocolException ex) {
            // Une erreur passagère de lecture ne déclare pas la tâche distante terminée.
            return current;
        }
    }

    /** Fournit une précision demandée par l'agent distant ({@code TASK_STATE_INPUT_REQUIRED}). */
    public A2aDelegationRecord replyInput(String owner, String actor, String id, String reply) {
        if (reply == null || reply.isBlank()) {
            throw new IllegalArgumentException("La réponse utilisateur ne peut pas être vide");
        }
        A2aDelegationRecord current = get(owner, id);
        if (current.state() != A2aTaskState.TASK_STATE_INPUT_REQUIRED) {
            throw new A2aDelegationConflictException(
                    "Une précision n'est acceptée qu'en état TASK_STATE_INPUT_REQUIRED (état actuel : "
                            + current.state() + ")");
        }
        A2aTask remote = registry.sendMessage(current.agentId(), reply, current.contextId(),
                current.delegationContext(), callTimeout(current));
        A2aDelegationRecord updated = updateFromRemote(current, remote);
        supervision.auditAction(actor, "Précision transmise à l'agent A2A " + current.agentId(),
                "Délégation " + id + " -> " + updated.state());
        return updated;
    }

    /** Propage l'annulation ({@code tasks/cancel}) à l'agent distant et clôture la délégation. */
    public A2aDelegationRecord cancel(String owner, String actor, String id) {
        A2aDelegationRecord current = get(owner, id);
        if (current.state().isTerminal()) {
            throw new A2aDelegationConflictException("Délégation A2A déjà terminée (" + current.state() + ")");
        }
        String note = "Annulation demandée par " + actor;
        A2aTaskState nextState = A2aTaskState.TASK_STATE_CANCELED;
        if (current.remoteTaskId() != null && !current.remoteTaskId().isBlank()) {
            try {
                A2aTask remote = registry.cancelTask(current.agentId(), current.remoteTaskId());
                nextState = remote.state().isTerminal() ? remote.state() : A2aTaskState.TASK_STATE_CANCELED;
                if (remote.statusMessage() != null && !remote.statusMessage().isBlank()) {
                    note = remote.statusMessage();
                }
            }
            catch (RuntimeException ex) {
                // Annulation distante non confirmée : signalé explicitement sans prétendre au succès distant.
                nextState = A2aTaskState.TASK_STATE_UNSPECIFIED;
                note = "Annulation locale enregistrée ; confirmation distante indisponible";
            }
        }
        A2aDelegationRecord updated = replaceState(current, current.remoteTaskId(), current.contextId(),
                nextState, note, current.artifacts());
        supervision.auditAction(actor, "Annulation de délégation A2A vers " + current.agentId(),
                "Délégation " + id + " -> " + updated.state());
        return updated;
    }

    private A2aDelegationRecord dispatch(A2aDelegationRecord submitted, String actor) {
        try {
            A2aTask remote = registry.sendMessage(submitted.agentId(), submitted.inputMessage(),
                    submitted.contextId(), submitted.delegationContext(), callTimeout(submitted));
            A2aDelegationRecord updated = updateFromRemote(submitted, remote);
            supervision.auditAction(actor, "Réponse A2A reçue de " + submitted.agentId(),
                    "Délégation " + submitted.id() + " -> " + updated.state());
            return updated;
        }
        catch (RuntimeException ex) {
            A2aDelegationRecord failed = replaceState(submitted, submitted.remoteTaskId(), submitted.contextId(),
                    A2aTaskState.TASK_STATE_FAILED,
                    ex.getMessage() == null ? "Échec de la délégation A2A" : ex.getMessage(),
                    List.of());
            supervision.auditAction(actor, "Échec délégation A2A vers " + submitted.agentId(),
                    "Délégation " + submitted.id());
            return failed;
        }
    }

    /**
     * Le délai d'un envoi bloquant : ce qui reste avant l'échéance de la délégation, jamais moins que
     * {@code request-timeout} ni plus que {@code stream-timeout}. Un pas de mission de 5 min échouait
     * à 30 s, l'appel ne connaissant que le délai général.
     */
    private Duration callTimeout(A2aDelegationRecord record) {
        Duration floor = properties.requestTimeout();
        if (record.expiresAt() == null) return floor;
        Duration remaining = Duration.between(clock.instant(), record.expiresAt());
        if (remaining.compareTo(floor) < 0) return floor;
        return remaining.compareTo(properties.streamTimeout()) > 0 ? properties.streamTimeout() : remaining;
    }

    private A2aDelegationRecord applyExpirationIfNeeded(A2aDelegationRecord current) {
        if (current.state().isTerminal() || current.expiresAt() == null
                || !clock.instant().isAfter(current.expiresAt())) {
            return current;
        }
        if (current.remoteTaskId() != null && !current.remoteTaskId().isBlank()) {
            try {
                registry.cancelTask(current.agentId(), current.remoteTaskId());
            }
            catch (RuntimeException ignored) {
                // Meilleur effort : l'expiration locale reste enregistrée.
            }
        }
        return replaceState(current, current.remoteTaskId(), current.contextId(),
                A2aTaskState.TASK_STATE_FAILED, "Délégation A2A expirée", current.artifacts());
    }

    private A2aDelegationRecord updateFromRemote(A2aDelegationRecord current, A2aTask remote) {
        String remoteId = (remote.id() == null || remote.id().isBlank()) ? current.remoteTaskId() : remote.id();
        String ctxId = (remote.contextId() == null || remote.contextId().isBlank()) ? current.contextId() : remote.contextId();
        List<A2aTask.Artifact> artifacts = remote.artifacts().isEmpty() ? current.artifacts() : remote.artifacts();
        return replaceState(current, remoteId, ctxId, remote.state(), remote.statusMessage(), artifacts);
    }

    private A2aDelegationRecord replaceState(A2aDelegationRecord current, String remoteTaskId, String contextId,
                                             A2aTaskState nextState, String statusMessage,
                                             List<A2aTask.Artifact> artifacts) {
        Instant now = clock.instant();
        String hash = A2aDelegationRecord.computeEvidenceHash(nextState, statusMessage, artifacts);
        A2aDelegationRecord next = new A2aDelegationRecord(
                current.id(), current.owner(), current.actor(), current.idempotencyKey(), current.agentId(),
                remoteTaskId, contextId, current.workspaceRequestId(), current.durableTaskId(),
                nextState, current.inputMessage(), statusMessage, artifacts, hash,
                current.delegationContext(), current.expiresAt(), current.revision() + 1,
                current.createdAt(), now);
        if (!repository.replace(next, current.revision())) {
            return repository.findById(current.owner(), current.id()).orElse(next);
        }
        return next;
    }

    public record SubmitCommand(
            String agentId,
            String message,
            String contextId,
            String idempotencyKey,
            boolean async,
            Duration ttl,
            String workspaceRequestId,
            String durableTaskId,
            A2aDelegationContext delegationContext) {
    }
}
