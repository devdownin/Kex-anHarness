// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.net.URI;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.AlertInstance;
import com.kex.agent.amis.AmisModels.AlertStatus;
import com.kex.agent.amis.AmisModels.AlertTransition;
import com.kex.agent.amis.AmisModels.AuditEntry;
import com.kex.agent.amis.AmisModels.AuditIntegrity;
import com.kex.agent.amis.AmisModels.DetectionResult;
import com.kex.agent.amis.AmisModels.FormatType;
import com.kex.agent.amis.AmisModels.HealthState;
import com.kex.agent.amis.AmisModels.IngestionRejection;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.NotificationStatus;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.QuarantineItem;
import com.kex.agent.amis.AmisModels.QuarantineReason;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.RawNotification;
import com.kex.agent.amis.AmisModels.RawStoragePolicy;
import com.kex.agent.amis.AmisModels.Severity;
import com.kex.agent.amis.AmisModels.SourceHealth;
import com.kex.agent.amis.AmisModels.UnknownFormatGroup;
import com.kex.agent.config.ActorIdentity;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Contrôleur REST multi-tenant d'administration et de consultation AMIS (§14.1–§14.4). Toutes les
 * réponses respectent l'isolation par {@link ActorIdentity#tenantOf(Principal)}, la pagination bornée
 * ({@code <= 100}), l'absence de secrets en clair et les erreurs RFC 9457 ({@link ProblemDetail}).
 */
@RestController
@ConditionalOnProperty(prefix = "kex.agent.amis", name = "enabled", havingValue = "true")
public final class AmisMonitoringController {

    private static final int MAX_PAGE_SIZE = 100;

    public record NotificationMetadata(
            String id,
            String tenantId,
            String sourceId,
            String sourceKey,
            Instant receivedAt,
            String contentType,
            int sizeBytes,
            String sha256Raw,
            RawStoragePolicy storagePolicy,
            List<String> scrubbedFields,
            int truncatedBySender,
            int overflowCount,
            NotificationStatus status,
            FormatType detectedFormat,
            String structureHash,
            DetectionResult detection) {

        static NotificationMetadata from(RawNotification n, DetectionResult det) {
            return new NotificationMetadata(n.id(), n.tenantId(), n.sourceId(), n.sourceKey(),
                    n.receivedAt(), n.contentType(), n.sizeBytes(), n.sha256Raw(), n.storagePolicy(),
                    n.scrubbedFields(), n.truncatedBySender(), n.overflowCount(), n.status(),
                    n.detectedFormat(), n.structureHash(), det);
        }
    }

    public record RotateSecretRequest(String action, String newSecret, String reason) {}

    public record DismissRequest(String reason) {}

    public record ParserTestRequest(String parserId, String sourceId, Object payload) {}

    public record ParserTestResponse(DetectionResult detection, String selectedParserId, ParseResult parseResult) {}

    public record AmisHealthSummary(
            String status,
            int totalSources,
            Map<HealthState, Long> sourcesByState,
            int openQuarantineCount,
            int recentRejectionsCount,
            long outboxPendingCount,
            long outboxOldestAgeSeconds) {}

    public record PromqlQueryRequest(
            String promql,
            Instant start,
            Instant end,
            Long stepSeconds,
            Long timeoutSeconds,
            Integer maxSeries) {}

    public record EvaluateRequirementsRequest(List<AmisRequirementFacade.EvaluationRequest> requests) {}

    public record ParserTransitionRequest(
            AmisModels.ParserLifecycleState targetState,
            String reason,
            List<Object> samples) {}

    private final SourceRegistryService sourceRegistry;
    private final WebhookIngestionService ingestion;
    private final AlertLifecycleService lifecycle;
    private final ParserRegistry parserRegistry;
    private final DeclarativeParserService declarativeParsers;
    private final AmisReplayService replayService;
    private final AmisOutboxService outboxService;
    private final AmisAuditService audit;
    private final AmisStore store;
    private final PromqlGuard promqlGuard;
    private final AmisPrometheusClient prometheusClient;
    private final PushPullReconciler reconciler;
    private final AmisRequirementFacade requirementFacade;
    private final AmisUnknownFormatProposer unknownFormatProposer;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public AmisMonitoringController(SourceRegistryService sourceRegistry, WebhookIngestionService ingestion,
                                    AlertLifecycleService lifecycle, ParserRegistry parserRegistry,
                                    DeclarativeParserService declarativeParsers, AmisReplayService replayService,
                                    AmisOutboxService outboxService, AmisAuditService audit, AmisStore store,
                                    PromqlGuard promqlGuard, AmisPrometheusClient prometheusClient,
                                    PushPullReconciler reconciler, AmisRequirementFacade requirementFacade,
                                    AmisUnknownFormatProposer unknownFormatProposer,
                                    com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.sourceRegistry = sourceRegistry;
        this.ingestion = ingestion;
        this.lifecycle = lifecycle;
        this.parserRegistry = parserRegistry;
        this.declarativeParsers = declarativeParsers;
        this.replayService = replayService;
        this.outboxService = outboxService;
        this.audit = audit;
        this.store = store;
        this.promqlGuard = promqlGuard;
        this.prometheusClient = prometheusClient;
        this.reconciler = reconciler;
        this.requirementFacade = requirementFacade;
        this.unknownFormatProposer = unknownFormatProposer;
        this.objectMapper = objectMapper;
    }

    // ── §14.1 Sources ──

    @GetMapping("/api/v1/monitoring/sources")
    public List<MonitoringSource> listSources(Principal principal) {
        return sourceRegistry.list(tenant(principal));
    }

    @PostMapping("/api/v1/monitoring/sources")
    public ResponseEntity<SourceRegistryService.CreatedSource> createSource(
            Principal principal, @RequestBody SourceRegistryService.CreateSourceCommand cmd) {
        SourceRegistryService.CreatedSource created = sourceRegistry.create(tenant(principal), actor(principal), cmd);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/api/v1/monitoring/sources/{id}")
    public MonitoringSource getSource(Principal principal, @PathVariable String id) {
        return sourceRegistry.findById(tenant(principal), id)
                .orElseThrow(() -> new NoSuchElementException("Source introuvable : " + id));
    }

    @PutMapping("/api/v1/monitoring/sources/{id}")
    public MonitoringSource updateSource(Principal principal, @PathVariable String id,
                                         @RequestBody SourceRegistryService.CreateSourceCommand cmd) {
        return sourceRegistry.update(tenant(principal), actor(principal), id, cmd);
    }

    @DeleteMapping("/api/v1/monitoring/sources/{id}")
    public ResponseEntity<Void> deleteSource(Principal principal, @PathVariable String id,
                                             @RequestParam(defaultValue = "false") boolean hard,
                                             @RequestParam(required = false) String reason) {
        boolean removed = sourceRegistry.disableOrDelete(tenant(principal), actor(principal), id, hard, reason);
        return removed ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @PostMapping("/api/v1/monitoring/sources/{id}/rotate-secret")
    public ResponseEntity<?> rotateSecret(Principal principal, @PathVariable String id,
                                          @RequestBody(required = false) RotateSecretRequest req) {
        String action = (req == null || req.action() == null || req.action().isBlank()) ? "start" : req.action();
        String reason = req == null ? null : req.reason();
        if ("complete".equalsIgnoreCase(action)) {
            return ResponseEntity.ok(sourceRegistry.completeSecretRotation(
                    tenant(principal), actor(principal), id, reason));
        }
        return ResponseEntity.ok(sourceRegistry.startSecretRotation(
                tenant(principal), actor(principal), id, req == null ? null : req.newSecret(), reason));
    }

    @GetMapping("/api/v1/monitoring/sources/{id}/health")
    public SourceHealth sourceHealth(Principal principal, @PathVariable String id) {
        return sourceRegistry.health(tenant(principal), id)
                .orElseThrow(() -> new NoSuchElementException("Santé de source introuvable : " + id));
    }

    @PostMapping("/api/v1/monitoring/sources/{id}/test")
    public AmisPrometheusClient.ConnectionTestResult testSource(Principal principal, @PathVariable String id) {
        String tenantId = tenant(principal);
        MonitoringSource source = sourceRegistry.findById(tenantId, id)
                .orElseThrow(() -> new NoSuchElementException("Source introuvable : " + id));
        AmisPrometheusClient.ConnectionTestResult result;
        if (source.type() == AmisModels.SourceType.PROMETHEUS) {
            result = prometheusClient.testConnection(source);
            if (result.reachable()) {
                sourceRegistry.recordPullSuccess(source, result.latencyMs());
            } else {
                sourceRegistry.recordPullFailure(source, result.errorCategory(), result.latencyMs());
            }
        } else {
            result = new AmisPrometheusClient.ConnectionTestResult(true, null, 0L, null,
                    "Source Push prête (endpoint configuré)");
        }
        audit.record(tenantId, actor(principal), "SOURCE_TESTED", "MONITORING_SOURCE", id,
                null, "reachable=" + result.reachable() + ",latencyMs=" + result.latencyMs());
        return result;
    }

    @PostMapping("/api/v1/monitoring/sources/{id}/query")
    public ResponseEntity<?> querySource(Principal principal, @PathVariable String id,
                                         @RequestBody PromqlQueryRequest req) {
        String tenantId = tenant(principal);
        if (req == null) {
            throw new IllegalArgumentException("Corps de requête PromQL obligatoire");
        }
        MonitoringSource source = sourceRegistry.findById(tenantId, id)
                .orElseThrow(() -> new NoSuchElementException("Source introuvable : " + id));
        if (source.type() != AmisModels.SourceType.PROMETHEUS) {
            throw new IllegalArgumentException("Les requêtes PromQL sont réservées aux sources PROMETHEUS");
        }
        java.time.Duration timeout = req.timeoutSeconds() == null ? null : java.time.Duration.ofSeconds(req.timeoutSeconds());
        if (req.start() != null || req.end() != null) {
            java.time.Duration step = req.stepSeconds() == null ? null : java.time.Duration.ofSeconds(req.stepSeconds());
            PromqlGuard.ValidatedRangeQuery validated = promqlGuard.validateRange(
                    req.promql(), source.enforcedLabelMatchers(), req.start(), req.end(),
                    step, timeout, req.maxSeries());
            audit.record(tenantId, actor(principal), "PROMQL_RANGE_EXECUTED", "MONITORING_SOURCE", id,
                    null, "len=" + validated.promql().length());
            return ResponseEntity.ok(prometheusClient.queryRange(source, validated));
        }
        PromqlGuard.ValidatedQuery validated = promqlGuard.validateInstant(
                req.promql(), source.enforcedLabelMatchers(), timeout, req.maxSeries());
        audit.record(tenantId, actor(principal), "PROMQL_INSTANT_EXECUTED", "MONITORING_SOURCE", id,
                null, "len=" + validated.promql().length());
        return ResponseEntity.ok(prometheusClient.queryInstant(source, validated));
    }

    @PostMapping("/api/v1/monitoring/sources/{id}/reconcile")
    public PushPullReconciler.ReconciliationSummary reconcileSource(Principal principal, @PathVariable String id) {
        String tenantId = tenant(principal);
        MonitoringSource source = sourceRegistry.findById(tenantId, id)
                .orElseThrow(() -> new NoSuchElementException("Source introuvable : " + id));
        PushPullReconciler.ReconciliationSummary summary = reconciler.reconcile(source);
        audit.record(tenantId, actor(principal), "SOURCE_RECONCILED", "MONITORING_SOURCE", id,
                null, "available=" + summary.sourceAvailable() + ",mismatches=" + summary.mismatchesDetected());
        return summary;
    }

    // ── §14.5 Façade ENF multi-Prometheus ──

    @PostMapping("/api/v1/monitoring/requirements/evaluate")
    public List<AmisRequirementFacade.EvaluationResult> evaluateRequirements(
            Principal principal, @RequestBody EvaluateRequirementsRequest req) {
        if (req == null || req.requests() == null) {
            throw new IllegalArgumentException("Liste requests obligatoire");
        }
        return requirementFacade.evaluate(tenant(principal), req.requests());
    }

    // ── §14.2 Notifications & Rejets ──

    @GetMapping("/api/v1/ingestion/notifications")
    public List<NotificationMetadata> listNotifications(
            Principal principal,
            @RequestParam(required = false) String sourceId,
            @RequestParam(defaultValue = "50") int limit) {
        String tenantId = tenant(principal);
        List<RawNotification> notifications = store.listNotifications(tenantId, sourceId, bounded(limit));
        Map<String, DetectionResult> detections = store.findDetections(
                tenantId, notifications.stream().map(RawNotification::id).toList());
        return notifications.stream()
                .map(n -> NotificationMetadata.from(n, detections.get(n.id())))
                .toList();
    }

    @GetMapping("/api/v1/ingestion/notifications/{id}")
    public NotificationMetadata getNotification(Principal principal, @PathVariable String id) {
        String tenantId = tenant(principal);
        RawNotification n = store.findNotification(tenantId, id)
                .orElseThrow(() -> new NoSuchElementException("Notification introuvable : " + id));
        return NotificationMetadata.from(n, store.findDetection(tenantId, id).orElse(null));
    }

    @GetMapping(value = "/api/v1/ingestion/notifications/{id}/payload", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> getRawPayload(Principal principal, @PathVariable String id,
                                                @RequestParam(required = false) String reason) {
        String body = ingestion.readRawPayload(tenant(principal), actor(principal), id, reason);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body);
    }

    @GetMapping("/api/v1/ingestion/rejections")
    public List<IngestionRejection> listRejections(Principal principal,
                                                   @RequestParam(defaultValue = "50") int limit) {
        return store.listRejections(tenant(principal), bounded(limit));
    }

    // ── §14.3 Parseurs, Formats inconnus, Quarantaine & Replay ──

    @GetMapping("/api/v1/monitoring/parsers")
    public List<ParserRegistry.ParserInfo> listParsers(Principal principal) {
        List<ParserRegistry.ParserInfo> out = new java.util.ArrayList<>(parserRegistry.listParsers());
        for (AmisModels.DeclarativeParserDefinition d : declarativeParsers.listDefinitions(tenant(principal), null, null)) {
            out.add(new ParserRegistry.ParserInfo(d.parserId(), d.parserVersion(), d.priority(),
                    FormatType.CUSTOM_DECLARED_FORMAT));
        }
        return out;
    }

    @PostMapping("/api/v1/monitoring/parsers")
    public ResponseEntity<AmisModels.DeclarativeParserDefinition> createDeclarativeParser(
            Principal principal, @RequestBody DeclarativeParserService.CreateDeclarativeParserCommand cmd) {
        AmisModels.DeclarativeParserDefinition created = declarativeParsers.createDraft(
                tenant(principal), actor(principal), cmd);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/api/v1/monitoring/parsers/{id}")
    public ResponseEntity<?> getParser(Principal principal, @PathVariable String id) {
        var decl = declarativeParsers.findById(tenant(principal), id);
        if (decl.isPresent()) {
            return ResponseEntity.ok(decl.get());
        }
        List<AmisModels.DeclarativeParserDefinition> versions = declarativeParsers.listDefinitions(
                tenant(principal), id, null);
        if (!versions.isEmpty()) {
            return ResponseEntity.ok(versions);
        }
        AlertPayloadParser builtIn = parserRegistry.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Parseur introuvable : " + id));
        return ResponseEntity.ok(new ParserRegistry.ParserInfo(
                builtIn.parserId(), builtIn.parserVersion(), builtIn.priority(), builtIn.formatType()));
    }

    @GetMapping("/api/v1/monitoring/parsers/{id}/shadow-report")
    public DeclarativeParserService.ShadowReport shadowReport(
            Principal principal, @PathVariable String id,
            @RequestParam(defaultValue = "50") int limit) {
        String tenantId = tenant(principal);
        String parserId = declarativeParsers.findById(tenantId, id)
                .map(AmisModels.DeclarativeParserDefinition::parserId)
                .orElse(id);
        return declarativeParsers.shadowReport(tenantId, parserId, bounded(limit));
    }

    @PostMapping("/api/v1/monitoring/parsers/{id}/transition")
    public AmisModels.DeclarativeParserDefinition transitionParser(
            Principal principal, @PathVariable String id,
            @RequestBody ParserTransitionRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("Corps de transition obligatoire");
        }
        List<JsonNode> sampleNodes = req.samples() == null ? List.of()
                : req.samples().stream().<JsonNode>map(objectMapper::valueToTree).toList();
        return declarativeParsers.transition(tenant(principal), actor(principal), id,
                req.targetState(), req.reason(), sampleNodes);
    }

    @PostMapping("/api/v1/monitoring/parsers/test")
    public ParserTestResponse testParser(Principal principal, @RequestBody ParserTestRequest req) {
        if (req == null || req.payload() == null) {
            throw new IllegalArgumentException("payload JSON obligatoire");
        }
        JsonNode payloadNode = objectMapper.valueToTree(req.payload());
        String tenantId = tenant(principal);
        MonitoringSource source = (req.sourceId() == null || req.sourceId().isBlank()) ? null
                : sourceRegistry.findById(tenantId, req.sourceId()).orElse(null);
        List<AlertPayloadParser> activeDecl = declarativeParsers.activeParsersFor(tenantId);
        ParserRegistry.Resolution resolution = parserRegistry.resolve(payloadNode, source, activeDecl);
        AlertPayloadParser selected;
        if (req.parserId() != null && !req.parserId().isBlank()) {
            selected = declarativeParsers.findCompiledVersion(tenantId, req.parserId(), null)
                    .or(() -> parserRegistry.findById(req.parserId()))
                    .orElseThrow(() -> new NoSuchElementException("Parseur introuvable : " + req.parserId()));
        } else {
            selected = resolution.parser().orElse(null);
        }
        ParseResult parsed = selected == null ? null
                : selected.parse(payloadNode, new AlertPayloadParser.ParseContext(source,
                        source == null ? 500 : source.maxAlertsPerPayload()));
        return new ParserTestResponse(resolution.detection(),
                selected == null ? null : selected.parserId(), parsed);
    }

    @GetMapping("/api/v1/monitoring/formats/unknown")
    public List<UnknownFormatGroup> listUnknownFormats(Principal principal) {
        return store.listUnknownFormatGroups(tenant(principal));
    }

    @PostMapping("/api/v1/monitoring/formats/unknown/{structureHash}/propose-mapping")
    public ResponseEntity<AmisUnknownFormatProposer.ProposedMappingResult> proposeUnknownFormatMapping(
            Principal principal,
            @PathVariable String structureHash,
            @RequestBody(required = false) AmisUnknownFormatProposer.ProposeMappingRequest req) {
        AmisUnknownFormatProposer.ProposedMappingResult proposed = unknownFormatProposer.proposeDraft(
                tenant(principal), actor(principal), structureHash, req);
        return ResponseEntity.status(HttpStatus.CREATED).body(proposed);
    }

    @GetMapping("/api/v1/monitoring/quarantine")
    public List<QuarantineItem> listQuarantine(
            Principal principal,
            @RequestParam(required = false) QuarantineStatus status,
            @RequestParam(required = false) QuarantineReason reason,
            @RequestParam(defaultValue = "50") int limit) {
        return store.listQuarantine(tenant(principal), status, reason, bounded(limit));
    }

    @GetMapping("/api/v1/monitoring/quarantine/{id}")
    public QuarantineItem getQuarantine(Principal principal, @PathVariable String id) {
        return store.findQuarantine(tenant(principal), id)
                .orElseThrow(() -> new NoSuchElementException("Élément de quarantaine introuvable : " + id));
    }

    @PostMapping("/api/v1/monitoring/quarantine/{id}/dismiss")
    public QuarantineItem dismissQuarantine(Principal principal, @PathVariable String id,
                                            @RequestBody(required = false) DismissRequest req) {
        return lifecycle.dismissQuarantine(tenant(principal), actor(principal), id,
                req == null ? null : req.reason());
    }

    @PostMapping("/api/v1/monitoring/replay-jobs")
    public ResponseEntity<AmisModels.ReplayJob> createReplayJob(
            Principal principal, @RequestBody AmisReplayService.CreateReplayJobCommand cmd) {
        AmisModels.ReplayJob job = replayService.createAndRun(tenant(principal), actor(principal), cmd);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(job);
    }

    @GetMapping("/api/v1/monitoring/replay-jobs/{jobId}")
    public AmisModels.ReplayJob getReplayJob(Principal principal, @PathVariable String jobId) {
        return replayService.findJob(tenant(principal), jobId)
                .orElseThrow(() -> new NoSuchElementException("Job de replay introuvable : " + jobId));
    }

    @PostMapping("/api/v1/monitoring/replay-jobs/{jobId}/cancel")
    public AmisModels.ReplayJob cancelReplayJob(Principal principal, @PathVariable String jobId) {
        return replayService.cancel(tenant(principal), actor(principal), jobId);
    }

    // ── §14.4 Alertes, Événements, Santé & Audit ──

    @GetMapping("/api/v1/monitoring/alerts")
    public List<AlertInstance> listAlerts(
            Principal principal,
            @RequestParam(required = false) AlertStatus status,
            @RequestParam(required = false) Severity severity,
            @RequestParam(required = false) String sourceKey,
            @RequestParam(defaultValue = "50") int limit) {
        return store.listAlertInstances(tenant(principal), status, severity, sourceKey, bounded(limit));
    }

    @GetMapping("/api/v1/monitoring/alerts/{id}")
    public AlertInstance getAlert(Principal principal, @PathVariable String id) {
        return store.findAlertInstanceById(tenant(principal), id)
                .orElseThrow(() -> new NoSuchElementException("Alerte introuvable : " + id));
    }

    @GetMapping("/api/v1/monitoring/alerts/{id}/history")
    public List<AlertTransition> alertHistory(Principal principal, @PathVariable String id) {
        String tenantId = tenant(principal);
        store.findAlertInstanceById(tenantId, id)
                .orElseThrow(() -> new NoSuchElementException("Alerte introuvable : " + id));
        return store.listTransitions(tenantId, id);
    }

    @GetMapping("/api/v1/monitoring/events")
    public List<AlertEvent> listEvents(
            Principal principal,
            @RequestParam(required = false) String sourceKey,
            @RequestParam(defaultValue = "50") int limit) {
        return store.listEvents(tenant(principal), sourceKey, bounded(limit));
    }

    @GetMapping("/api/v1/monitoring/health")
    public AmisHealthSummary healthSummary(Principal principal) {
        String tenantId = tenant(principal);
        Map<HealthState, Long> counts = store.countSourcesByHealth(tenantId);
        int totalSources = (int) counts.values().stream().mapToLong(Long::longValue).sum();
        int openQ = Math.toIntExact(store.countQuarantine(tenantId, QuarantineStatus.OPEN));
        int rej = Math.toIntExact(store.countRejections(tenantId));
        long outboxPending = outboxService.pendingCount(tenantId);
        long outboxAgeSec = outboxService.oldestPendingAgeSeconds(tenantId);
        String overall = counts.getOrDefault(HealthState.DOWN, 0L) > 0 ? "DEGRADED" : "UP";
        return new AmisHealthSummary(overall, totalSources, counts, openQ, rej, outboxPending, outboxAgeSec);
    }

    @GetMapping("/api/v1/monitoring/audit")
    public List<AuditEntry> listAudit(Principal principal, @RequestParam(defaultValue = "50") int limit) {
        return audit.list(tenant(principal), bounded(limit));
    }

    @GetMapping("/api/v1/monitoring/audit/integrity")
    public AuditIntegrity verifyAudit(Principal principal) {
        return audit.verifyIntegrity(tenant(principal));
    }

    // ── Erreurs RFC 9457 (ProblemDetail) ──

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<ProblemDetail> notFound(NoSuchElementException ex) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", ex.getMessage());
    }

    @ExceptionHandler({
            IllegalArgumentException.class,
            AmisEndpointValidator.SecurityException.class,
            PromqlGuard.PromqlRejectedException.class
    })
    public ResponseEntity<ProblemDetail> badRequest(RuntimeException ex) {
        String code;
        if (ex instanceof AmisEndpointValidator.SecurityException) {
            code = "SSRF_REJECTED";
        } else if (ex instanceof PromqlGuard.PromqlRejectedException) {
            code = "PROMQL_REJECTED";
        } else {
            code = "INVALID_REQUEST";
        }
        return problem(HttpStatus.BAD_REQUEST, code, ex.getMessage());
    }

    @ExceptionHandler(AmisPrometheusClient.UnavailableException.class)
    public ResponseEntity<ProblemDetail> serviceUnavailable(AmisPrometheusClient.UnavailableException ex) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "SOURCE_UNAVAILABLE", ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ProblemDetail> conflict(IllegalStateException ex) {
        return problem(HttpStatus.CONFLICT, "CONFLICT", ex.getMessage());
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String errorCode, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setType(URI.create("urn:argos:amis:error:" + errorCode.toLowerCase()));
        pd.setProperty("errorCode", errorCode);
        pd.setProperty("correlationId", UUID.randomUUID().toString());
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(pd);
    }

    private static int bounded(int limit) {
        return Math.max(1, Math.min(limit, MAX_PAGE_SIZE));
    }

    private static String tenant(Principal principal) {
        String t = ActorIdentity.tenantOf(principal);
        if (t == null || t.isBlank()) {
            throw new IllegalArgumentException("Identité de locataire absente");
        }
        return t;
    }

    private static String actor(Principal principal) {
        return principal == null ? "anonymous" : principal.getName();
    }
}
