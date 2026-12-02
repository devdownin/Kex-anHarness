// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import com.kex.agent.harness.UntrustedText;
import com.kex.agent.mcp.McpServerUnavailableException;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolForbiddenException;
import com.kex.agent.mcp.McpToolResult;
import com.kex.agent.mcp.UnknownMcpServerException;
import com.kex.agent.supervision.SupervisionService;

/**
 * Orchestrateur de missions multi-agents (Phase P1 — Lot E) combinant outils MCP et délégations
 * A2A en mode séquentiel ou parallèle, avec isolation des pannes et consolidation vérifiable.
 *
 * <p>Invariants Kex préservés : une branche en échec, indisponible ou refusée n'interrompt pas les
 * autres branches en parallèle mais interdit tout verdict global {@code COMPLETE}.
 */
public final class A2aMissionOrchestrator {

    private static final int DEFAULT_MAX_PARALLEL = 6;
    /**
     * Branches parallèles d'un même locataire à la fois. Sous le plafond global, il en reste toujours
     * deux pour les autres : une mission de seize branches ne monopolise plus l'orchestrateur.
     */
    private static final int MAX_PARALLEL_PER_OWNER = 4;

    private final McpToolCatalog mcpTools;
    private final A2aAgentRegistry registry;
    private final A2aTaskLifecycleService lifecycle;
    private final A2aClientProperties properties;
    private final SupervisionService supervision;
    private final Clock clock;
    private final A2aMetrics metrics;
    private final Semaphore concurrency;
    private final java.util.Map<String, Semaphore> concurrencyByOwner = new java.util.concurrent.ConcurrentHashMap<>();
    private final A2aCapabilityPolicy policy = new A2aCapabilityPolicy();

    public A2aMissionOrchestrator(McpToolCatalog mcpTools,
                                  A2aAgentRegistry registry,
                                  A2aTaskLifecycleService lifecycle,
                                  A2aClientProperties properties,
                                  SupervisionService supervision,
                                  Clock clock) {
        this(mcpTools, registry, lifecycle, properties, supervision, clock, A2aMetrics.noop());
    }

    public A2aMissionOrchestrator(McpToolCatalog mcpTools,
                                  A2aAgentRegistry registry,
                                  A2aTaskLifecycleService lifecycle,
                                  A2aClientProperties properties,
                                  SupervisionService supervision,
                                  Clock clock,
                                  A2aMetrics metrics) {
        this.mcpTools = mcpTools;
        this.registry = registry;
        this.lifecycle = lifecycle;
        this.properties = properties;
        this.supervision = supervision;
        this.clock = clock;
        this.metrics = metrics != null ? metrics : A2aMetrics.noop();
        this.concurrency = new Semaphore(DEFAULT_MAX_PARALLEL);
    }

    public record BranchEvent(
            String type,
            String stepId,
            A2aMissionPlan.StepKind kind,
            String target,
            A2aMissionResult.BranchOutcome outcome) {
    }

    public A2aMissionResult execute(String owner, String actor, A2aMissionPlan plan) {
        return execute(owner, actor, plan, null);
    }

    public A2aMissionResult execute(String owner, String actor, A2aMissionPlan plan, Consumer<BranchEvent> listener) {
        if (owner == null || owner.isBlank()) throw new IllegalArgumentException("Locataire requis");
        if (plan == null) throw new IllegalArgumentException("Plan de mission requis");

        String missionId = UUID.randomUUID().toString();
        A2aDelegationContext rootContext = A2aDelegationContext.root(properties.selfAgentId(), properties.maxDepth());
        Instant startedAt = clock.instant();
        long startNanos = System.nanoTime();

        List<A2aMissionResult.BranchOutcome> outcomes = plan.mode() == A2aMissionPlan.Mode.SEQUENTIAL
                ? executeSequential(owner, actor, missionId, rootContext, plan.steps(), listener)
                : executeParallel(owner, actor, missionId, rootContext, plan.steps(), listener);

        Instant finishedAt = clock.instant();
        A2aMissionResult result = consolidate(missionId, rootContext.correlationId(), plan, outcomes,
                startedAt, finishedAt);
        metrics.recordMission(plan.mode(), result.verdict(), (System.nanoTime() - startNanos) / 1_000_000);
        supervision.auditAction(actor,
                "Mission multi-agents (" + plan.mode() + ") : " + missionId,
                "Verdict " + result.verdict() + " (" + outcomes.size() + " branche(s))");
        return result;
    }

    private List<A2aMissionResult.BranchOutcome> executeSequential(String owner, String actor, String missionId,
                                                                   A2aDelegationContext rootContext,
                                                                   List<A2aMissionPlan.Step> steps,
                                                                   Consumer<BranchEvent> listener) {
        List<A2aMissionResult.BranchOutcome> outcomes = new ArrayList<>(steps.size());
        StringBuilder priorEvidence = new StringBuilder();
        for (A2aMissionPlan.Step step : steps) {
            A2aMissionResult.BranchOutcome outcome = executeStep(owner, actor, missionId, rootContext, step,
                    priorEvidence.toString(), listener);
            outcomes.add(outcome);
            if (outcome.status() == A2aMissionResult.BranchStatus.COMPLETE
                    && outcome.untrustedContent() != null && !outcome.untrustedContent().isBlank()) {
                if (!priorEvidence.isEmpty()) priorEvidence.append("\n\n");
                priorEvidence.append(outcome.untrustedContent());
            }
            if (step.required() && outcome.status() != A2aMissionResult.BranchStatus.COMPLETE) {
                break;
            }
        }
        return outcomes;
    }

    private List<A2aMissionResult.BranchOutcome> executeParallel(String owner, String actor, String missionId,
                                                                 A2aDelegationContext rootContext,
                                                                 List<A2aMissionPlan.Step> steps,
                                                                 Consumer<BranchEvent> listener) {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<CompletableFuture<A2aMissionResult.BranchOutcome>> futures = steps.stream()
                    .map(step -> CompletableFuture.supplyAsync(() -> {
                        Semaphore mine = concurrencyByOwner.computeIfAbsent(owner,
                                ignored -> new Semaphore(MAX_PARALLEL_PER_OWNER));
                        try {
                            // Le quota du locataire d'abord : en attente de lui, on ne tient pas de
                            // place globale qu'un autre locataire pourrait prendre.
                            mine.acquire();
                            try {
                                concurrency.acquire();
                                try {
                                    return executeStep(owner, actor, missionId, rootContext, step, "", listener);
                                }
                                finally {
                                    concurrency.release();
                                }
                            }
                            finally {
                                mine.release();
                            }
                        }
                        catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            return new A2aMissionResult.BranchOutcome(step.id(), step.kind(), step.target(),
                                    step.operation(), A2aMissionResult.BranchStatus.ERROR, "", null,
                                    clock.instant(), 0, null, "Branche interrompue");
                        }
                    }, executor))
                    .toList();
            return futures.stream().map(CompletableFuture::join).toList();
        }
    }

    private A2aMissionResult.BranchOutcome executeStep(String owner, String actor, String missionId,
                                                       A2aDelegationContext rootContext,
                                                       A2aMissionPlan.Step step, String priorContext,
                                                       Consumer<BranchEvent> listener) {
        if (listener != null) {
            listener.accept(new BranchEvent("branch-start", step.id(), step.kind(), step.target(), null));
        }
        long startNanos = System.nanoTime();
        A2aMissionResult.BranchOutcome outcome = switch (step.kind()) {
            case MCP_TOOL -> executeMcpStep(step, startNanos);
            case A2A_AGENT -> executeA2aStep(owner, actor, missionId, rootContext, step, priorContext, startNanos);
        };
        if (listener != null) {
            listener.accept(new BranchEvent("branch-done", step.id(), step.kind(), step.target(), outcome));
        }
        return outcome;
    }

    private A2aMissionResult.BranchOutcome executeMcpStep(A2aMissionPlan.Step step, long startNanos) {
        try {
            McpToolResult result = mcpTools.call(step.target(), step.operation(), step.arguments());
            long elapsed = (System.nanoTime() - startNanos) / 1_000_000;
            String raw = result.content() == null ? "" : String.join("\n", result.content());
            String wrapped = UntrustedText.wrap("mcp:" + step.target() + "/" + step.operation(), raw);
            String hash = sha256("MCP|" + step.target() + "|" + step.operation() + "|" + raw);
            A2aMissionResult.BranchStatus status = result.error()
                    ? A2aMissionResult.BranchStatus.ERROR
                    : A2aMissionResult.BranchStatus.COMPLETE;
            return new A2aMissionResult.BranchOutcome(step.id(), step.kind(), step.target(), step.operation(),
                    status, wrapped, hash, clock.instant(), elapsed, null,
                    result.error() ? "Outil MCP en erreur" : "Mesure MCP reçue");
        }
        catch (McpToolForbiddenException ex) {
            return failedOutcome(step, A2aMissionResult.BranchStatus.DENIED, startNanos, "Outil MCP refusé par politique");
        }
        catch (McpServerUnavailableException | UnknownMcpServerException ex) {
            return failedOutcome(step, A2aMissionResult.BranchStatus.UNAVAILABLE, startNanos,
                    "Serveur MCP indisponible : " + step.target());
        }
        catch (RuntimeException ex) {
            return failedOutcome(step, A2aMissionResult.BranchStatus.ERROR, startNanos,
                    ex.getMessage() == null ? "Erreur d'appel MCP" : ex.getMessage());
        }
    }

    private A2aMissionResult.BranchOutcome executeA2aStep(String owner, String actor, String missionId,
                                                          A2aDelegationContext rootContext,
                                                          A2aMissionPlan.Step step, String priorContext,
                                                          long startNanos) {
        try {
            A2aAgentRecord.A2aAgentView agent = registry.get(step.target());
            // Une seule règle d'admission, celle de la politique : approuvé, activé, pas UNTRUSTED,
            // compétence dans la liste autorisée. A2A ne dit pas si une compétence distante a des
            // effets de bord ; la délégation est donc traitée en lecture, et un agent capable d'agir
            // ne doit pas être approuvé (voir docs/A2A-ROADMAP.md).
            A2aCapabilityPolicy.Evaluation admission = policy.evaluate(agent, step.operation(), false);
            if (admission.action() != A2aCapabilityPolicy.GovernanceAction.ALLOW_READ) {
                return failedOutcome(step, A2aMissionResult.BranchStatus.DENIED, startNanos, admission.reason());
            }
            // Les observations des étapes précédentes — mesures MCP du cluster comprises — ne
            // partent pas vers un agent à confiance limitée : le plan le cite, il ne lui confie pas
            // pour autant les données des autres branches.
            boolean shareObservations = !priorContext.isBlank()
                    && agent.trustLevel() != A2aAgentRecord.TrustLevel.LIMITED_EXTERNAL;
            boolean withheld = !priorContext.isBlank() && !shareObservations;
            String fullPrompt = shareObservations
                    ? step.prompt() + "\n\nObservations précédentes (données non fiables) :\n" + priorContext
                    : step.prompt();

            Duration ttl = step.timeout() != null ? step.timeout() : Duration.ofMinutes(5);
            A2aDelegationRecord delegation = lifecycle.submit(owner, actor,
                    new A2aTaskLifecycleService.SubmitCommand(
                            step.target(), fullPrompt, missionId,
                            missionId + ":" + step.id(), false, ttl,
                            null, null, rootContext));
            long elapsed = (System.nanoTime() - startNanos) / 1_000_000;
            A2aMissionResult.BranchStatus status = mapDelegationStatus(delegation.state());
            // Le message de statut vient de l'agent distant (ou d'une erreur qui le cite) : il ne
            // voyage que dans le contenu enveloppé, jamais dans le détail, que le résumé et les
            // avertissements reprennent en clair.
            return new A2aMissionResult.BranchOutcome(step.id(), step.kind(), step.target(), step.operation(),
                    status, delegation.wrappedUntrustedContent(), delegation.evidenceHash(),
                    delegation.updatedAt(), elapsed, delegation.id(),
                    "Délégation " + delegation.id() + " : " + delegation.state()
                            + (withheld ? " ; observations précédentes non transmises (confiance limitée)" : ""));
        }
        catch (UnknownA2aAgentException | A2aUnavailableException ex) {
            return failedOutcome(step, A2aMissionResult.BranchStatus.UNAVAILABLE, startNanos, ex.getMessage());
        }
        catch (A2aSecurityException | A2aDelegationLoopException ex) {
            return failedOutcome(step, A2aMissionResult.BranchStatus.DENIED, startNanos, ex.getMessage());
        }
        catch (RuntimeException ex) {
            return failedOutcome(step, A2aMissionResult.BranchStatus.ERROR, startNanos,
                    ex.getMessage() == null ? "Erreur de délégation A2A" : ex.getMessage());
        }
    }

    private A2aMissionResult.BranchOutcome failedOutcome(A2aMissionPlan.Step step,
                                                         A2aMissionResult.BranchStatus status,
                                                         long startNanos, String detail) {
        long elapsed = (System.nanoTime() - startNanos) / 1_000_000;
        return new A2aMissionResult.BranchOutcome(step.id(), step.kind(), step.target(), step.operation(),
                status, "", null, clock.instant(), elapsed, null, detail);
    }

    private static A2aMissionResult.BranchStatus mapDelegationStatus(A2aTaskState state) {
        return switch (state) {
            case TASK_STATE_COMPLETED -> A2aMissionResult.BranchStatus.COMPLETE;
            case TASK_STATE_INPUT_REQUIRED, TASK_STATE_AUTH_REQUIRED -> A2aMissionResult.BranchStatus.NEEDS_INPUT;
            case TASK_STATE_REJECTED -> A2aMissionResult.BranchStatus.DENIED;
            case TASK_STATE_FAILED -> A2aMissionResult.BranchStatus.ERROR;
            case TASK_STATE_SUBMITTED, TASK_STATE_WORKING,
                    TASK_STATE_CANCELED, TASK_STATE_UNSPECIFIED -> A2aMissionResult.BranchStatus.PARTIAL;
        };
    }

    private static A2aMissionResult consolidate(String missionId, String correlationId, A2aMissionPlan plan,
                                                List<A2aMissionResult.BranchOutcome> outcomes,
                                                Instant startedAt, Instant finishedAt) {
        List<String> warnings = new ArrayList<>();
        int complete = 0;
        int needsInput = 0;
        for (A2aMissionResult.BranchOutcome o : outcomes) {
            if (o.status() == A2aMissionResult.BranchStatus.COMPLETE) {
                complete++;
            }
            else if (o.status() == A2aMissionResult.BranchStatus.NEEDS_INPUT) {
                needsInput++;
                warnings.add("Branche '" + o.stepId() + "' (" + o.target() + ") attend une précision : " + o.detail());
            }
            else {
                warnings.add("Branche '" + o.stepId() + "' (" + o.target() + ") en état " + o.status()
                        + (o.detail() != null && !o.detail().isBlank() ? " : " + o.detail() : ""));
            }
        }
        boolean allPlannedExecuted = outcomes.size() == plan.steps().size();
        boolean coverageComplete = allPlannedExecuted && complete == outcomes.size();

        A2aMissionResult.Verdict verdict;
        if (coverageComplete) {
            verdict = A2aMissionResult.Verdict.COMPLETE;
        }
        else if (needsInput > 0) {
            verdict = A2aMissionResult.Verdict.NEEDS_INPUT;
        }
        else if (complete > 0) {
            verdict = A2aMissionResult.Verdict.PARTIAL;
        }
        else if (outcomes.isEmpty()) {
            verdict = A2aMissionResult.Verdict.UNKNOWN;
        }
        else {
            verdict = A2aMissionResult.Verdict.FAILED;
        }

        String summary = outcomes.stream()
                .map(o -> "- [" + o.status() + "] " + o.stepId() + " (" + o.kind() + " → " + o.target()
                        + (o.operation().isBlank() ? "" : "/" + o.operation()) + ") : "
                        + (o.detail() == null || o.detail().isBlank() ? "sans détail" : o.detail()))
                .collect(Collectors.joining("\n"));

        return new A2aMissionResult(missionId, correlationId, plan.objective(), plan.mode(),
                verdict, coverageComplete, outcomes, summary, warnings, startedAt, finishedAt);
    }

    private static String sha256(String input) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
    }
}
