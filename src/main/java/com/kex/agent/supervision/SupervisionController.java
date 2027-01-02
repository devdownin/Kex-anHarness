// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Le Control Center : observer, comprendre, décider, agir, vérifier. Conditionné sur la propriété
 * et non sur la présence du service, comme la base de connaissance : une condition sur bean dépend
 * de l'ordre d'enregistrement, une condition sur propriété non.
 *
 * <p>L'acteur inscrit à l'audit est le principal authentifié. Avec le seul {@code kex.agent.api-key}
 * historique, il désigne le jeton, pas une personne : tracer une identité que le système ne connaît
 * pas serait une fiction. {@code kex.agent.api-keys} nomme les jetons — chaque nom devient alors le
 * principal, donc l'acteur réellement inscrit.
 */
@RestController
@RequestMapping("/api/agent/supervision")
@ConditionalOnProperty(prefix = "kex.agent.supervision", name = "enabled", havingValue = "true",
        matchIfMissing = true)
class SupervisionController {

    private final SupervisionService supervision;
    private final WebhookNotifier notifier;
    private final RejectionFeedbackService feedback;

    SupervisionController(SupervisionService supervision, WebhookNotifier notifier) {
        this(supervision, notifier, (RejectionFeedbackService) null);
    }

    @Autowired
    SupervisionController(SupervisionService supervision, WebhookNotifier notifier,
                          ObjectProvider<RejectionFeedbackService> feedback) {
        this(supervision, notifier, feedback == null ? null : feedback.getIfAvailable());
    }

    SupervisionController(SupervisionService supervision, WebhookNotifier notifier,
                          RejectionFeedbackService feedback) {
        this.supervision = supervision;
        this.notifier = notifier;
        this.feedback = feedback;
    }

    @GetMapping("/overview")
    Overview overview() {
        return supervision.overview();
    }

    @GetMapping("/status")
    AgentStatus status() {
        return supervision.status();
    }

    @GetMapping("/processes")
    List<ProcessSnapshot> processes() {
        return supervision.snapshots();
    }

    @GetMapping("/processes/definitions")
    List<MonitoredProcess> processDefinitions() {
        return supervision.processes();
    }

    @PostMapping("/processes")
    @ResponseStatus(HttpStatus.CREATED)
    MonitoredProcess createProcess(@Valid @RequestBody ProcessCreationRequest request, Principal principal) {
        return supervision.createProcess(request, actor(principal));
    }

    @ExceptionHandler(ProcessDefinitionConflict.class)
    ResponseEntity<ProblemDetail> processConflict(ProcessDefinitionConflict ex) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(detail);
    }

    /** Dédupliquées et priorisées : deux cycles voyant le même symptôme signalent un incident. */
    @GetMapping("/alerts")
    List<Alert> alerts() {
        return supervision.alerts();
    }

    /** Ce que la liste active ne montre plus : alertes non confirmées d'abord, puis résolues. */
    @GetMapping("/alerts/history")
    List<AlertEpisode> alertHistory() {
        return supervision.alertHistory();
    }

    /** L'épisode et tout son suivi. Son identifiant, et non celui de l'alerte, qui porte un titre libre. */
    @GetMapping("/alerts/episodes/{episode}")
    AlertEpisode alertEpisode(@PathVariable String episode) {
        return supervision.alertEpisode(episode);
    }

    @PostMapping("/alerts/episodes/{episode}/take")
    AlertEpisode takeAlert(@PathVariable String episode, @Valid @RequestBody(required = false) AlertTakeRequest request,
                           Principal principal) {
        return supervision.takeAlert(episode, request == null ? null : request.expectedOwner(),
                request == null ? null : request.note(), actor(principal));
    }

    @PostMapping("/alerts/episodes/{episode}/handover")
    AlertEpisode handOverAlert(@PathVariable String episode, @Valid @RequestBody AlertHandoverRequest request,
                               Principal principal) {
        return supervision.handOverAlert(episode, request.recipient(), request.note(), actor(principal));
    }

    @PostMapping("/alerts/episodes/{episode}/notes")
    AlertEpisode noteAlert(@PathVariable String episode, @Valid @RequestBody AlertNoteRequest request,
                           Principal principal) {
        return supervision.noteAlert(episode, request.note(), actor(principal));
    }

    /** Mesure de l'agent lui-même : sans elle, son autonomie se règle à l'aveugle. */
    @GetMapping("/performance")
    AgentPerformance performance() {
        return supervision.performance();
    }

    @GetMapping("/cycles")
    List<CycleReport> cycles() {
        return supervision.cycles();
    }

    /** Étapes réellement atteintes par le cycle actif ; 204 quand aucun cycle ne tourne. */
    @GetMapping("/cycles/current")
    ResponseEntity<CycleProgress> currentCycle() {
        CycleProgress current = supervision.currentCycle();
        return current == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(current);
    }

    /** Déclenchement manuel : c'est le « Exécuter maintenant » de l'en-tête. */
    @PostMapping("/cycles")
    CycleReport runCycle(Principal principal) {
        return supervision.runCycle(actor(principal));
    }

    @GetMapping("/decisions")
    List<Decision> decisions() {
        return supervision.decisions();
    }

    @GetMapping("/decisions/{decision}")
    Decision decision(@PathVariable String decision) {
        return supervision.decision(decision);
    }

    /** L'appel exact qu'enverrait l'approbation : 204 quand aucun outil n'est lié à la capacité. */
    @GetMapping("/decisions/{decision}/call")
    ResponseEntity<PlannedCall> plannedCall(@PathVariable String decision) {
        return supervision.plannedCall(supervision.decision(decision)).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/decisions/pending")
    List<Decision> pending() {
        return supervision.pending();
    }

    /** Un déploiement connu n'a pas à se lire comme un incident — voir {@link MaintenanceWindow}. */
    @PostMapping("/processes/{process}/maintenance")
    MaintenanceWindow declareMaintenance(@PathVariable String process,
                                        @Valid @RequestBody MaintenanceRequest request, Principal principal) {
        return supervision.declareMaintenance(process, request.duration(), request.reason(), actor(principal));
    }

    @DeleteMapping("/processes/{process}/maintenance")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void endMaintenance(@PathVariable String process, Principal principal) {
        supervision.endMaintenance(process, actor(principal));
    }

    /** Tendance d'un processus précis à travers les derniers cycles. */
    @GetMapping("/processes/{process}/history")
    List<ProcessHistoryPoint> processHistory(@PathVariable String process) {
        return supervision.processHistory(process);
    }

    /** Tous les processus sur les mêmes cycles : la grille de la console, en un appel. */
    @GetMapping("/history")
    SupervisionHistory history(@RequestParam(defaultValue = "20") int limit) {
        return supervision.history(limit);
    }

    @PostMapping("/decisions/{decision}/approve")
    Decision approve(@PathVariable String decision, Principal principal) {
        return supervision.approve(decision, actor(principal));
    }

    @PostMapping("/decisions/{decision}/reject")
    Decision reject(@PathVariable String decision,
                    @RequestBody(required = false) RejectionRequest request,
                    Principal principal) {
        String actor = actor(principal);
        String formattedReason = request == null ? null : request.formattedReason();
        Decision rejected = supervision.reject(decision, formattedReason, actor);
        if (feedback != null) {
            feedback.record(rejected, request == null ? null : request.category(),
                    request == null ? null : request.reason(), actor);
        }
        return rejected;
    }

    /** Synthèse canonique ({@code argos-rejection-feedback/v1}) des motifs de refus opérateur. */
    @GetMapping("/feedback/summary")
    RejectionFeedbackService.FeedbackSummary feedbackSummary() {
        return feedback == null
                ? new RejectionFeedbackService.FeedbackSummary(
                        RejectionFeedbackService.SCHEMA, 0, Map.of(), Map.of(), List.of())
                : feedback.summary();
    }

    @GetMapping("/audit")
    List<AuditEntry> audit() {
        return supervision.audit();
    }

    /**
     * L'audit relu maillon par maillon : une entrée modifiée, retirée ou intercalée après coup rompt
     * la chaîne, et la réponse dit à quel rang. Rien ne s'y corrige : c'est un constat.
     */
    @GetMapping("/audit/integrity")
    AuditIntegrity auditIntegrity() {
        return supervision.auditIntegrity();
    }

    @GetMapping("/policy")
    SupervisionPolicy policy() {
        return supervision.policy();
    }

    /** Le niveau N0–N3 déclaré pour chaque capacité ; {@code null} : non déclaré, jamais deviné. */
    @GetMapping("/risks")
    Map<Capability, RiskLevel> risks() {
        return supervision.risks();
    }

    /** État de qualification d'autonomie par couple {@code (processus, capacité)}. */
    @GetMapping("/qualifications")
    List<AutonomyQualification> qualifications() {
        return supervision.qualifications();
    }

    /** Requalification humaine explicite d'un couple rétrogradé (réservée {@code ADMIN}). */
    @PostMapping("/qualifications/{process}/{capability}/requalify")
    AutonomyQualification requalify(@PathVariable String process, @PathVariable Capability capability,
                                    Principal principal) {
        return supervision.requalify(process, capability, actor(principal));
    }

    @PutMapping("/policy")
    SupervisionPolicy updatePolicy(@Valid @RequestBody PolicyUpdate update, Principal principal) {
        return supervision.updatePolicy(update, actor(principal));
    }

    @PostMapping("/pause")
    AgentStatus pause(Principal principal) {
        return supervision.pause(actor(principal));
    }

    @PostMapping("/resume")
    AgentStatus resume(Principal principal) {
        return supervision.resume(actor(principal));
    }

    /**
     * Vérifie {@code kex.agent.supervision.notify.webhook-url} sans attendre qu'un cycle NOTIFY
     * réel le découvre en échec — la seule capacité dont le système cible est une personne, donc la
     * seule que rien d'autre ne peut exercer avant qu'une vraie anomalie ne s'y prête.
     */
    @PostMapping("/notify/test")
    WebhookTestResult testNotification(Principal principal) {
        String actor = actor(principal);
        Optional<String> failure = notifier.send("Test depuis Argos Supervisor",
                "Déclenché manuellement par " + actor + " pour vérifier la configuration du webhook.");
        supervision.auditAction(actor, "Test du webhook de notification",
                failure.isEmpty() ? "Envoyé" : "Échec : " + failure.get());
        return new WebhookTestResult(failure.isEmpty(), failure.orElse(null));
    }

    private static String actor(Principal principal) {
        return principal == null ? "Anonyme" : principal.getName();
    }

    /** Conflit et non erreur d'appelant : la demande est valide, c'est l'état qui la refuse. */
    @ExceptionHandler({AgentPausedException.class, CycleInProgressException.class,
            DecisionNotPendingException.class, DecisionInProgressException.class,
            AlertFollowUpConflictException.class})
    ProblemDetail conflict(RuntimeException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
    }

    @ExceptionHandler(UnknownDecisionException.class)
    ProblemDetail unknownDecision(UnknownDecisionException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(UnknownAlertException.class)
    ProblemDetail unknownAlert(UnknownAlertException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }

    @ExceptionHandler(UnknownProcessException.class)
    ProblemDetail unknownProcess(UnknownProcessException ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
    }
}
