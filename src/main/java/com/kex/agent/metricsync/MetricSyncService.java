// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.kafka.MetricReconciliationContract;
import com.kex.agent.kafka.MetricReconciliationContract.Command;
import com.kex.agent.kafka.MetricReconciliationContract.Outcome;
import com.kex.agent.kafka.MetricReconciliationContract.Request;
import com.kex.agent.kafka.MetricReconciliationContract.Response;
import com.kex.agent.manifest.ManifestStore;
import com.kex.agent.manifest.ReceivedManifest;
import com.kex.agent.metricsync.MetricTranslation.Plan;
import com.kex.agent.metricsync.MetricTranslation.PlannedProcess;
import com.kex.agent.proposal.ProposalConflictException;
import com.kex.agent.proposal.ProposalForbiddenException;
import com.kex.agent.proposal.ProposalNotFoundException;
import com.kex.agent.proposal.ProposalService;
import com.kex.agent.proposal.ProposalState;
import com.kex.agent.proposal.SupervisionProposal;
import com.kex.agent.supervision.MonitoredProcess;
import com.kex.agent.supervision.ProcessObservation;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.supervision.SupervisionService.ProcessReconcileOutcome;
import com.kex.agent.supervision.SupervisionService.ProcessReconcileResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Applique à Explorer (et, en opt-in via {@code sync-processes}, à la supervision des processus
 * d'Argos Supervisor) une proposition approuvée, vérifie ce qui a été gardé, et cherche ensuite la
 * dérive (A2.6). {@code APPROVED → APPLYING → APPLIED → VERIFIED}, ou {@code FAILED}.
 *
 * <p>Une proposition porte un identifiant de commande à elle ({@code argos-<id>}), le même à chaque
 * essai : une application coupée par une panne d'Explorer reprend avec cet identifiant, et ce
 * qu'Explorer avait déjà appliqué revient {@code UNCHANGED}. Rien n'est créé deux fois — l'identifiant
 * de métrique est de toute façon dérivé de la clé par Explorer.
 *
 * <p>Ce qu'un manifeste ne déclare plus est déprécié, jamais supprimé ; seules les métriques marquées
 * {@link MetricSyncProperties#managedBy()} sous les clés de ce composant et de cet environnement
 * sont touchées. Une métrique faite à la main dans Explorer ou un processus manuel sans le même
 * {@code componentId} n'est jamais écrasé.
 */
public class MetricSyncService {

    private static final Logger log = LoggerFactory.getLogger(MetricSyncService.class);

    /** L'acteur du cycle : jamais celui qui a approuvé, qui est un humain. */
    public static final String SYSTEM_ACTOR = "argos-sync";
    /** Début du motif d'un échec qui se reprend seul au cycle suivant. */
    static final String RETRYABLE = "Explorer indisponible";

    private final ProposalService proposals;
    private final ManifestStore manifests;
    private final ExplorerMetricsClient explorer;
    private final MetricSyncProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final SupervisionService supervision;
    private final MeterRegistry meters;
    private final Map<String, DriftReport> drift = new ConcurrentHashMap<>();

    public MetricSyncService(ProposalService proposals, ManifestStore manifests, ExplorerMetricsClient explorer,
                             MetricSyncProperties properties, ObjectMapper objectMapper, Clock clock) {
        this(proposals, manifests, explorer, properties, objectMapper, clock, null, null);
    }

    public MetricSyncService(ProposalService proposals, ManifestStore manifests, ExplorerMetricsClient explorer,
                             MetricSyncProperties properties, ObjectMapper objectMapper, Clock clock,
                             SupervisionService supervision, MeterRegistry meters) {
        if (properties.environment() == null || properties.environment().isBlank()) {
            throw new IllegalStateException("kex.agent.argos.sync.environment est obligatoire : il choisit les topics"
                    + " physiques et les ENF applicables, et ne se devine pas");
        }
        this.proposals = proposals;
        this.manifests = manifests;
        this.explorer = explorer;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.supervision = supervision;
        this.meters = meters;
    }

    /** Ce qu'une application a fait : la proposition, les ENF écartées, ce que la vérification a trouvé. */
    public record Application(SupervisionProposal proposal, List<MetricTranslation.Skipped> skipped,
                              List<String> findings) {
    }

    /** L'état de la configuration d'un composant dans Explorer (et Supervisor), au dernier contrôle. */
    public record DriftReport(String componentId, String proposalId, String commit, Instant checkedAt,
                              DriftStatus status, List<String> findings) {
    }

    /** {@code UNKNOWN} : Explorer n'a pas pu être lu, ce qui ne prouve pas l'absence de dérive. */
    public enum DriftStatus {
        CONFORM, DRIFTED, UNKNOWN
    }

    /** Ce qui serait envoyé, sans rien envoyer : ce qu'un approbateur veut voir. */
    public Plan plan(String proposalId) {
        return plan(get(proposalId));
    }

    static String commandId(SupervisionProposal proposal) {
        return "argos-" + proposal.id();
    }

    /**
     * Applique, reprend ou vérifie selon l'état. L'approbateur ne peut pas être l'exécutant, à la
     * reprise comme au premier essai.
     */
    public synchronized Application apply(String proposalId, String actor) {
        SupervisionProposal proposal = get(proposalId);
        if (actor.equals(proposal.approvedBy())) {
            throw new ProposalForbiddenException(actor + " a approuvé cette proposition et ne peut pas l'exécuter");
        }
        Plan plan = plan(proposal);
        switch (proposal.state()) {
            case APPROVED, FAILED -> proposal = proposals.transition(proposal.id(), ProposalState.APPLYING, actor,
                    proposal.state() == ProposalState.FAILED ? "Reprise" : "Application à Explorer");
            case APPLYING, APPLIED -> {
                // Reprise d'une application interrompue, ou vérification restée en attente.
            }
            default -> throw new ProposalConflictException("Proposition " + proposal.id() + " en " + proposal.state()
                    + " : rien à appliquer");
        }
        if (proposal.state() == ProposalState.APPLYING) {
            proposal = send(proposal, plan, actor);
            if (proposal.state() != ProposalState.APPLIED) {
                return new Application(proposal, plan.skipped(), List.of());
            }
        }
        return verify(proposal, plan, actor);
    }

    private SupervisionProposal send(SupervisionProposal proposal, Plan plan, String actor) {
        String explorerNote;
        try {
            List<Command> commands = new ArrayList<>(plan.commands());
            commands.addAll(deprecations(explorer.metrics(), plan));
            if (commands.isEmpty()) {
                explorerNote = "Aucune métrique à confier à Explorer";
            } else {
                Response response = explorer.reconcile(commandId(proposal), new Request(properties.managedBy(), commands));
                List<String> refused = refusals(commands, response);
                if (!refused.isEmpty()) {
                    return proposals.transition(proposal.id(), ProposalState.FAILED, actor,
                            "Explorer a refusé : " + String.join(" ; ", refused));
                }
                explorerNote = summary(response);
            }
        } catch (ExplorerMetricsClient.Unavailable e) {
            log.warn("ARGOS : application de {} interrompue, reprise au prochain cycle : {}", proposal.id(),
                    e.getMessage());
            return proposals.transition(proposal.id(), ProposalState.FAILED, actor, RETRYABLE + " : " + e.getMessage());
        } catch (ExplorerMetricsClient.Refused e) {
            return proposals.transition(proposal.id(), ProposalState.FAILED, actor, e.getMessage());
        }

        String processNote = "";
        if (properties.syncProcesses() && supervision != null && !plan.processes().isEmpty()) {
            List<ProcessReconcileResult> results = new ArrayList<>();
            List<String> conflicts = new ArrayList<>();
            for (PlannedProcess planned : plan.processes()) {
                ProcessReconcileResult result = supervision.reconcileProcess(planned.toMonitoredProcess(), actor);
                results.add(result);
                recordProcessOutcome(result.outcome());
                if (result.outcome() == ProcessReconcileOutcome.CONFLICT) {
                    conflicts.add(result.processId() + " (" + result.reason() + ")");
                }
            }
            if (!conflicts.isEmpty()) {
                return proposals.transition(proposal.id(), ProposalState.FAILED, actor,
                        "Processus Supervisor en conflit : " + String.join(" ; ", conflicts));
            }
            processNote = " ; " + processSummary(results);
        }
        return proposals.transition(proposal.id(), ProposalState.APPLIED, actor,
                explorerNote + processNote + skippedNote(plan));
    }

    private Application verify(SupervisionProposal proposal, Plan plan, String actor) {
        List<JsonNode> current;
        try {
            current = explorer.metrics();
        } catch (ExplorerMetricsClient.Unavailable e) {
            // Rien ne prouve encore qu'Explorer a gardé la configuration : elle reste APPLIED, et le
            // cycle suivant revérifie.
            return new Application(proposal, plan.skipped(), List.of(RETRYABLE + " : " + e.getMessage()));
        }
        List<String> findings = new ArrayList<>(findings(plan, current));
        findings.addAll(processFindings(plan));
        if (!findings.isEmpty()) {
            return new Application(proposals.transition(proposal.id(), ProposalState.FAILED, actor,
                    "Vérification : " + String.join(" ; ", findings)), plan.skipped(), List.copyOf(findings));
        }
        String verifiedReason = "Explorer porte les " + plan.commands().size() + " métrique(s) attendue(s)";
        if (properties.syncProcesses() && supervision != null && !plan.processes().isEmpty()) {
            verifiedReason += " ; Supervisor porte les " + plan.processes().size() + " processus attendu(s)";
        }
        SupervisionProposal verified = proposals.transition(proposal.id(), ProposalState.VERIFIED, actor, verifiedReason);
        for (SupervisionProposal older : proposals.list(null)) {
            if (older.componentId().equals(verified.componentId()) && !older.id().equals(verified.id())
                    && (older.state() == ProposalState.VERIFIED || older.state() == ProposalState.FAILED)) {
                proposals.transition(older.id(), ProposalState.SUPERSEDED, actor,
                        "Remplacée par le commit " + verified.commit() + ", vérifié");
            }
        }
        drift.put(verified.componentId(), new DriftReport(verified.componentId(), verified.id(), verified.commit(),
                clock.instant(), DriftStatus.CONFORM, List.of()));
        return new Application(verified, plan.skipped(), List.of());
    }

    /**
     * Le cycle : appliquer ce qui est approuvé, reprendre ce qu'une panne a interrompu, revérifier ce
     * qui attend, puis comparer Explorer (et Supervisor) à la dernière proposition vérifiée de chaque composant.
     */
    public void runCycle() {
        for (ProposalState state : List.of(ProposalState.APPROVED, ProposalState.APPLYING, ProposalState.FAILED,
                ProposalState.APPLIED)) {
            List<SupervisionProposal> due = new ArrayList<>(proposals.list(state));
            java.util.Collections.reverse(due);
            for (SupervisionProposal proposal : due) {
                if (state == ProposalState.FAILED && !retryable(proposal)) {
                    continue;
                }
                try {
                    apply(proposal.id(), SYSTEM_ACTOR);
                } catch (RuntimeException e) {
                    log.warn("ARGOS : proposition {} non appliquée : {}", proposal.id(), e.getMessage());
                }
            }
        }
        checkDrift();
    }

    /** La dérive : ce qu'Explorer et Supervisor portent aujourd'hui, comparé à la dernière proposition vérifiée. */
    public List<DriftReport> checkDrift() {
        Map<String, SupervisionProposal> latest = new LinkedHashMap<>();
        for (SupervisionProposal proposal : proposals.list(ProposalState.VERIFIED)) {
            latest.putIfAbsent(proposal.componentId(), proposal);
        }
        drift.keySet().retainAll(latest.keySet());
        if (latest.isEmpty()) {
            return List.of();
        }
        List<JsonNode> current;
        String unreadable = null;
        try {
            current = explorer.metrics();
        } catch (ExplorerMetricsClient.Unavailable e) {
            current = null;
            unreadable = RETRYABLE + " : " + e.getMessage();
        }
        for (SupervisionProposal proposal : latest.values()) {
            DriftReport report;
            if (current == null) {
                report = new DriftReport(proposal.componentId(), proposal.id(), proposal.commit(), clock.instant(),
                        DriftStatus.UNKNOWN, List.of(unreadable));
            } else {
                List<String> findings = new ArrayList<>();
                try {
                    Plan plan = plan(proposal);
                    findings.addAll(findings(plan, current));
                    findings.addAll(processFindings(plan));
                } catch (RuntimeException e) {
                    drift.put(proposal.componentId(), new DriftReport(proposal.componentId(), proposal.id(),
                            proposal.commit(), clock.instant(), DriftStatus.UNKNOWN, List.of(String.valueOf(e.getMessage()))));
                    continue;
                }
                report = new DriftReport(proposal.componentId(), proposal.id(), proposal.commit(), clock.instant(),
                        findings.isEmpty() ? DriftStatus.CONFORM : DriftStatus.DRIFTED, List.copyOf(findings));
                DriftReport previous = drift.get(proposal.componentId());
                if (!findings.isEmpty() && (previous == null || !findings.equals(previous.findings()))) {
                    log.warn("ARGOS : dérive de configuration de {} : {}", proposal.componentId(),
                            String.join(" ; ", findings));
                }
            }
            drift.put(proposal.componentId(), report);
        }
        return drift();
    }

    public List<DriftReport> drift() {
        return drift.values().stream().sorted(java.util.Comparator.comparing(DriftReport::componentId)).toList();
    }

    static boolean retryable(SupervisionProposal proposal) {
        List<SupervisionProposal.Transition> history = proposal.history();
        if (history.isEmpty()) {
            return false;
        }
        SupervisionProposal.Transition last = history.get(history.size() - 1);
        return last.to() == ProposalState.FAILED && last.reason() != null && last.reason().startsWith(RETRYABLE);
    }

    private Plan plan(SupervisionProposal proposal) {
        ReceivedManifest manifest = manifests.find(proposal.componentId(), proposal.commit())
                .orElseThrow(() -> new IllegalStateException("Manifeste " + proposal.componentId() + "@"
                        + proposal.commit() + " introuvable : la proposition ne peut pas être traduite"));
        try {
            return MetricTranslation.translate(proposal.componentId(), objectMapper.readTree(manifest.document()),
                    properties.environment());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Manifeste stocké illisible", e);
        }
    }

    /** Les métriques à nous, de ce composant et de cet environnement, que le manifeste ne déclare plus. */
    private List<Command> deprecations(Collection<JsonNode> current, Plan plan) {
        Set<String> planned = new HashSet<>();
        plan.commands().forEach(c -> planned.add(c.externalKey()));
        List<Command> deprecations = new ArrayList<>();
        for (JsonNode metric : current) {
            JsonNode management = metric.path("management");
            String key = text(management, "externalKey");
            if (properties.managedBy().equals(text(management, "managedBy"))
                    && MetricTranslation.ownsKey(key, plan.componentId(), plan.environment())
                    && !planned.contains(key) && !"DEPRECATED".equals(text(management, "state"))) {
                deprecations.add(new Command(key, "DEPRECATED", null));
            }
        }
        return deprecations;
    }

    private static List<String> refusals(List<Command> commands, Response response) {
        List<String> refused = new ArrayList<>();
        Map<String, Outcome> byKey = new HashMap<>();
        if (response != null && response.outcomes() != null) {
            response.outcomes().forEach(o -> byKey.put(o.externalKey(), o));
        }
        for (Command command : commands) {
            Outcome outcome = byKey.get(command.externalKey());
            if (outcome == null) {
                refused.add(command.externalKey() + " sans réponse");
            } else if (!MetricReconciliationContract.RESULTS.contains(outcome.result())
                    || "REJECTED".equals(outcome.result())) {
                refused.add(command.externalKey() + " " + outcome.result()
                        + (outcome.error() == null ? "" : " (" + outcome.error() + ")"));
            }
        }
        return refused;
    }

    /**
     * Ce qui, dans Explorer, ne correspond pas au plan : une clé absente, un état, un modèle, un
     * paramètre ou un seuil qui a changé, une métrique à nous que le manifeste ne déclare plus.
     */
    private List<String> findings(Plan plan, List<JsonNode> current) {
        Map<String, JsonNode> ours = new HashMap<>();
        for (JsonNode metric : current) {
            JsonNode management = metric.path("management");
            String key = text(management, "externalKey");
            if (properties.managedBy().equals(text(management, "managedBy"))
                    && MetricTranslation.ownsKey(key, plan.componentId(), plan.environment())) {
                ours.put(key, metric);
            }
        }
        List<String> findings = new ArrayList<>();
        for (Command command : plan.commands()) {
            JsonNode metric = ours.remove(command.externalKey());
            if (metric == null) {
                findings.add(command.externalKey() + " absente d'Explorer");
                continue;
            }
            String state = text(metric.path("management"), "state");
            if (!command.state().equals(state)) {
                findings.add(command.externalKey() + " en " + state + " au lieu de " + command.state());
            }
            Object templateType = command.metric().get("templateType");
            if (!Objects.equals(templateType, text(metric, "templateType"))) {
                findings.add(command.externalKey() + " : modèle " + text(metric, "templateType") + " au lieu de "
                        + templateType);
            }
            if (command.metric().get("templateParams") instanceof Map<?, ?> params) {
                params.forEach((name, expected) -> {
                    JsonNode actual = metric.path("templateParams").get(String.valueOf(name));
                    if (actual == null || !String.valueOf(expected).equals(actual.asText())) {
                        findings.add(command.externalKey() + " : " + name + " = "
                                + (actual == null ? "absent" : actual.asText()) + " au lieu de " + expected);
                    }
                });
            }
            if (command.metric().get("criticalThreshold") instanceof Double expected) {
                JsonNode actual = metric.get("criticalThreshold");
                if (actual == null || !actual.isNumber() || actual.doubleValue() != expected) {
                    findings.add(command.externalKey() + " : seuil critique "
                            + (actual == null || actual.isNull() ? "absent" : actual.asText()) + " au lieu de " + expected);
                }
            }
        }
        ours.forEach((key, metric) -> {
            String state = text(metric.path("management"), "state");
            if (!"DEPRECATED".equals(state)) {
                findings.add(key + " en " + state + " alors que le manifeste ne la déclare plus");
            }
        });
        return findings;
    }

    /** Vérifie que chaque processus planifié existe dans Argos Supervisor avec la même observation. */
    private List<String> processFindings(Plan plan) {
        if (!properties.syncProcesses() || supervision == null || plan.processes().isEmpty()) {
            return List.of();
        }
        Map<String, MonitoredProcess> byId = new HashMap<>();
        supervision.processes().forEach(p -> byId.put(p.id(), p));
        List<String> findings = new ArrayList<>();
        for (PlannedProcess planned : plan.processes()) {
            MonitoredProcess actual = byId.get(planned.processId());
            if (actual == null) {
                findings.add("processus " + planned.processId() + " absent de Supervisor");
                continue;
            }
            ProcessObservation obs = actual.observation();
            if (obs == null || !Objects.equals(planned.componentId(), obs.componentId())) {
                findings.add("processus " + planned.processId() + " : componentId "
                        + (obs == null ? "absent" : obs.componentId()) + " au lieu de " + planned.componentId());
                continue;
            }
            if (!Objects.equals(planned.topics(), obs.topics())) {
                findings.add("processus " + planned.processId() + " : topics " + obs.topics() + " au lieu de "
                        + planned.topics());
            }
            if (!Objects.equals(planned.consumerGroups(), obs.consumerGroups())) {
                findings.add("processus " + planned.processId() + " : consumerGroups " + obs.consumerGroups()
                        + " au lieu de " + planned.consumerGroups());
            }
            if (!Objects.equals(planned.businessKey(), obs.businessKey())) {
                findings.add("processus " + planned.processId() + " : businessKey " + obs.businessKey()
                        + " au lieu de " + planned.businessKey());
            }
        }
        return findings;
    }

    private void recordProcessOutcome(ProcessReconcileOutcome outcome) {
        if (meters == null || outcome == null) {
            return;
        }
        Counter.builder("kex.argos.process.reconciliations")
                .description("Réconciliations de processus ARGOS vers Supervisor, par issue")
                .tag("outcome", outcome.name().toLowerCase(Locale.ROOT))
                .register(meters)
                .increment();
    }

    private static String processSummary(List<ProcessReconcileResult> results) {
        Map<ProcessReconcileOutcome, Integer> counts = new java.util.EnumMap<>(ProcessReconcileOutcome.class);
        results.forEach(r -> counts.merge(r.outcome(), 1, Integer::sum));
        List<String> parts = new ArrayList<>();
        counts.forEach((outcome, count) -> parts.add(count + " " + outcome.name()));
        return "Supervisor processus : " + String.join(", ", parts);
    }

    private static String summary(Response response) {
        Map<String, Integer> counts = new java.util.TreeMap<>();
        response.outcomes().forEach(o -> counts.merge(o.result(), 1, Integer::sum));
        List<String> parts = new ArrayList<>();
        counts.forEach((result, count) -> parts.add(count + " " + result));
        return "Explorer : " + String.join(", ", parts);
    }

    private static String skippedNote(Plan plan) {
        if (plan.skipped().isEmpty()) {
            return "";
        }
        return " ; écartée(s) : " + String.join(", ", plan.skipped().stream().map(MetricTranslation.Skipped::nfrId).toList());
    }

    private SupervisionProposal get(String id) {
        return proposals.find(id).orElseThrow(() -> new ProposalNotFoundException(id));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isTextual() && !value.textValue().isBlank() ? value.textValue() : null;
    }
}
