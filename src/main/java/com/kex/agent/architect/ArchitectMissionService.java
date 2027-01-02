// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.architect;

import java.time.Clock;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.agent.AgentService;
import com.kex.agent.agent.AgentStructuredAnswer;
import com.kex.agent.agent.AgentUsage;
import com.kex.agent.agent.StructuredOutputException;
import com.kex.agent.agent.TokenBudgetService;
import com.kex.agent.architect.ArchitectMission.Status;
import com.kex.agent.config.RoutingDecision;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.mcp.McpToolResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * L'agent pilote Argos Architect. La boucle est écrite ici, pas confiée au modèle : une étape ne peut ni
 * être sautée ni être déclarée faite. Argos Architect dit quoi faire et contrôle chaque réponse ; le modèle
 * répond à une question à la fois, sans aucun outil.
 *
 * <p>Le modèle n'écrit donc rien lui-même. Ce qu'il répond passe par {@code submit_mission_step}, qui refuse
 * une citation fausse et n'écrit que des propositions dans le dossier de sortie. L'accord humain est le
 * lancement de la mission, par un {@code OPERATOR}, pour un dépôt, un dossier et un budget donnés.
 */
public class ArchitectMissionService {

    static final int MAX_ERRORS = 3;
    private static final int KEPT = 50;

    private static final Logger log = LoggerFactory.getLogger(ArchitectMissionService.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {
    };

    private final AgentService agent;
    private final McpToolCatalog tools;
    private final TokenBudgetService budgets;
    private final ArchitectMissionProperties properties;
    private final Supplier<String> defaultModel;
    private final Executor executor;
    private final Clock clock;
    private final ArchitectDiffAlertService diffAlerts;
    private final Map<String, Run> runs = new ConcurrentHashMap<>();

    public ArchitectMissionService(AgentService agent, McpToolCatalog tools, TokenBudgetService budgets,
                                   ArchitectMissionProperties properties, Supplier<String> defaultModel,
                                   Executor executor, Clock clock) {
        this(agent, tools, budgets, properties, defaultModel, executor, clock, null);
    }

    public ArchitectMissionService(AgentService agent, McpToolCatalog tools, TokenBudgetService budgets,
                                   ArchitectMissionProperties properties, Supplier<String> defaultModel,
                                   Executor executor, Clock clock, ArchitectDiffAlertService diffAlerts) {
        this.agent = agent;
        this.tools = tools;
        this.budgets = budgets;
        this.properties = properties;
        this.defaultModel = defaultModel;
        this.executor = executor;
        this.clock = clock;
        this.diffAlerts = diffAlerts;
    }

    private static final class Run {
        private final String tenant;
        private volatile ArchitectMission view;
        private volatile boolean stopAsked;

        private Run(String tenant, ArchitectMission view) {
            this.tenant = tenant;
            this.view = view;
        }
    }

    /** Lance une mission, ou reprend celle du dossier : Argos Architect sait où elle en était. */
    public ArchitectMission start(String tenant, String actor, ArchitectMission.Request request) {
        Run run;
        synchronized (runs) {
            List<Run> active = runs.values().stream().filter(r -> r.view.status() == Status.RUNNING).toList();
            if (active.stream().anyMatch(r -> r.view.outputDir().equals(request.outputDir()))) {
                throw new IllegalStateException("Une mission écrit déjà dans ce dossier.");
            }
            if (active.size() >= properties.maxConcurrent()) {
                throw new IllegalStateException(active.size() + " mission(s) en cours : attendre la fin de l'une d'elles.");
            }
            var now = clock.instant();
            run = new Run(tenant, new ArchitectMission(UUID.randomUUID().toString(), request.source(), request.outputDir(),
                    actor, Status.RUNNING, null, null, 0, Map.of(), null, now, now));
            runs.put(run.view.id(), run);
            forgetOldest();
        }
        try {
            Map<String, Object> arguments = new LinkedHashMap<>();
            arguments.put("source_path", request.source());
            arguments.put("output_dir", request.outputDir());
            put(arguments, "ref", request.ref());
            put(arguments, "depth", request.depth());
            put(arguments, "budget_usd", request.budgetUsd());
            // Fait avant de répondre : un chemin faux ou un dépôt qui interdit l'IA se dit tout de suite.
            Map<String, Object> opened = call("start_mission", arguments);
            // Argos Architect rend le chemin absolu ; les étapes suivantes l'emploient tel quel.
            update(run, Status.RUNNING, null, null, opened, null);
            String folder = opened.get("output_dir") instanceof String path ? path : request.outputDir();
            executor.execute(() -> drive(run, folder));
        }
        catch (RuntimeException ex) {
            runs.remove(run.view.id());
            throw ex;
        }
        return run.view;
    }

    public List<ArchitectMission> list(String tenant) {
        return runs.values().stream().filter(r -> r.tenant.equals(tenant)).map(r -> r.view)
                .sorted(Comparator.comparing(ArchitectMission::startedAt).reversed()).toList();
    }

    public ArchitectMission get(String tenant, String id) {
        return find(tenant, id).view;
    }

    /** L'étape en cours se termine : la couper perdrait un appel déjà payé. */
    public ArchitectMission stop(String tenant, String id) {
        Run run = find(tenant, id);
        run.stopAsked = true;
        return run.view;
    }

    private Run find(String tenant, String id) {
        Run run = runs.get(id);
        // Une mission d'un autre locataire répond comme une mission qui n'existe pas.
        if (run == null || !run.tenant.equals(tenant)) {
            throw new NoSuchElementException("Mission inconnue : " + id);
        }
        return run;
    }

    private void drive(Run run, String folder) {
        try {
            loop(run, folder);
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            end(run, Status.STOPPED, "L'agent s'arrête ; relancer reprend ici.");
        }
        catch (RuntimeException ex) {
            log.warn("Mission d'architecture {} arrêtée : {}", run.view.id(), ex.getMessage());
            end(run, Status.FAILED, ex.getMessage());
        }
    }

    private void loop(Run run, String folder) throws InterruptedException {
        int errors = 0;
        for (int steps = 1; steps <= properties.maxSteps(); steps++) {
            if (run.stopAsked) {
                end(run, Status.STOPPED, "Arrêtée à la demande ; relancer reprend ici.");
                return;
            }
            Map<String, Object> step = call("next_mission_step", Map.of("output_dir", folder));
            if ("done".equals(step.get("status"))) {
                Map<String, Object> progress = new LinkedHashMap<>(map(step.get("progress")));
                attachPostMissionDiff(run, folder, progress);
                update(run, Status.DONE, null, null, Map.copyOf(progress),
                        "budget".equals(step.get("stopped")) ? "Budget atteint : le reste n'a pas été examiné." : null);
                return;
            }
            String id = text(step, "step_id");
            update(run, Status.RUNNING, text(step, "phase_label"), text(step, "title"), map(step.get("progress")), null);
            if (!Boolean.TRUE.equals(step.get("needs_model"))) {
                analyse(run, folder, id);
                continue;
            }
            String error = answer(run, folder, id, step);
            errors = error == null ? 0 : errors + 1;
            if (errors >= MAX_ERRORS) {
                end(run, Status.FAILED, "Le modèle échoue : " + error + ". Ce qui est fait est gardé ; relancer reprend ici.");
                return;
            }
        }
        end(run, Status.STOPPED, "Limite de " + properties.maxSteps() + " étapes atteinte ; relancer reprend ici.");
    }

    /** Une étape sans modèle : Argos Architect travaille, et peut demander de repasser. */
    private void analyse(Run run, String folder, String step) throws InterruptedException {
        while ("working".equals(call("submit_mission_step", Map.of("output_dir", folder, "step_id", step)).get("status"))) {
            Thread.sleep(properties.retryDelay());
            if (run.stopAsked) {
                return;
            }
        }
    }

    /** @return la raison de l'échec du modèle, {@code null} s'il a répondu */
    private String answer(Run run, String folder, String id, Map<String, Object> step) {
        Map<String, Object> rendered = new LinkedHashMap<>();
        rendered.put("output_dir", folder);
        rendered.put("step_id", id);
        String error = null;
        try {
            AgentStructuredAnswer answer = agent.askStructuredOnce(run.tenant, text(step, "prompt"),
                    map(step.get("answer_schema")), properties.task(), authors(step));
            rendered.put("usage", usage(answer.usage(), answer.finishReason(), answer.routing()));
            if (answer.content() == null) {
                error = "réponse vide";
            }
            else {
                rendered.put("answer", answer.content());
            }
        }
        catch (StructuredOutputException ex) {
            // Une réponse illisible a coûté, elle aussi.
            rendered.put("usage", usage(ex.usage(), ex.finishReason(), ex.routing()));
            error = ex.getMessage();
        }
        catch (RuntimeException ex) {
            error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        }
        if (error != null) {
            rendered.put("error", error);
        }
        // Coupée au plafond de sortie, l'étape revient avec moins de sujets : ce n'est pas une panne du modèle.
        boolean split = Boolean.TRUE.equals(call("submit_mission_step", rendered).get("split"));
        return split ? null : error;
    }

    /** Une contre-vérification nomme les modèles qui ont écrit les risques : un modèle se relit mal lui-même. */
    private static Set<String> authors(Map<String, Object> step) {
        return step.get("avoid_models") instanceof List<?> models
                ? models.stream().filter(String.class::isInstance).map(String.class::cast).collect(Collectors.toUnmodifiableSet())
                : Set.of();
    }

    /** Ce qui n'est pas mesuré s'omet : Argos Architect l'écrit « inconnu », jamais zéro. */
    private Map<String, Object> usage(AgentUsage counted, String finishReason, RoutingDecision routing) {
        Map<String, Object> usage = new LinkedHashMap<>();
        put(usage, "model", routing == null ? defaultModel.get() : routing.model());
        put(usage, "finish_reason", finishReason);
        if (counted != null) {
            put(usage, "input_tokens", counted.inputTokens());
            put(usage, "output_tokens", counted.outputTokens());
            if (counted.inputTokens() != null && counted.outputTokens() != null) {
                long micros = budgets.cost(counted.inputTokens(), counted.outputTokens());
                // Zéro veut dire « aucun tarif configuré », pas « gratuit ».
                if (micros > 0) {
                    usage.put("cost_usd", micros / 1_000_000.0);
                }
            }
        }
        return usage;
    }

    private Map<String, Object> call(String tool, Map<String, Object> arguments) {
        // Ces outils sont réservés à la gouvernance dans une conversation ; ici, un humain a lancé la mission.
        McpToolResult result = tools.callGoverned(properties.connection(), tool, arguments);
        Map<String, Object> body = body(result);
        if (body.get("error") instanceof Map<?, ?> refusal) {
            throw new IllegalArgumentException(String.valueOf(refusal.get("message")));
        }
        if (result.error() || body.isEmpty()) {
            throw new IllegalStateException("Argos Architect n'a pas répondu à " + tool + " : "
                    + String.join(" ", result.content()));
        }
        return body;
    }

    private static Map<String, Object> body(McpToolResult result) {
        if (result.structuredContent() instanceof Map<?, ?> structured) {
            return map(structured);
        }
        for (String block : result.content()) {
            try {
                return JSON.readValue(block, OBJECT);
            }
            catch (JsonProcessingException ex) {
                // Un bloc de texte libre : le suivant porte peut-être l'objet.
            }
        }
        return Map.of();
    }

    private void end(Run run, Status status, String message) {
        update(run, status, run.view.phase(), run.view.title(), run.view.progress(), message);
    }

    private void update(Run run, Status status, String phase, String title, Map<String, Object> progress, String message) {
        ArchitectMission old = run.view;
        int steps = status == Status.RUNNING && phase != null ? old.steps() + 1 : old.steps();
        run.view = new ArchitectMission(old.id(), old.source(), old.outputDir(), old.actor(), status, phase, title, steps,
                progress, message, old.startedAt(), clock.instant());
    }

    private void attachPostMissionDiff(Run run, String currentDir, Map<String, Object> progress) {
        if (diffAlerts == null) {
            return;
        }
        String previousDir = runs.values().stream()
                .filter(other -> other != run && run.tenant.equals(other.tenant)
                        && other.view.status() == Status.DONE
                        && run.view.source().equals(other.view.source())
                        && !currentDir.equals(other.view.outputDir()))
                .map(other -> other.view)
                .max(Comparator.comparing(ArchitectMission::updatedAt))
                .map(ArchitectMission::outputDir)
                .orElse(null);
        if (previousDir == null) {
            return;
        }
        diffAlerts.evaluatePostMission(previousDir, currentDir, run.tenant).ifPresent(diff -> {
            progress.put("arch_diff_summary", diff.summary());
            if (!diff.alerts().isEmpty()) {
                progress.put("arch_diff_alerts", diff.alerts());
            }
            if (diff.surface() != null) {
                progress.put("arch_diff_surface", diff.surface());
            }
        });
    }

    private void forgetOldest() {
        runs.values().stream().map(r -> r.view).filter(v -> v.status() != Status.RUNNING)
                .sorted(Comparator.comparing(ArchitectMission::startedAt).reversed()).skip(KEPT)
                .map(ArchitectMission::id).toList().forEach(runs::remove);
    }

    private static void put(Map<String, Object> target, String key, Object value) {
        if (value != null && !"".equals(value)) {
            target.put(key, value);
        }
    }

    private static String text(Map<String, Object> source, String key) {
        return source.get(key) instanceof String value ? value : "";
    }

    private static Map<String, Object> map(Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (value instanceof Map<?, ?> source) {
            source.forEach((key, entry) -> out.put(String.valueOf(key), entry));
        }
        return out;
    }
}
