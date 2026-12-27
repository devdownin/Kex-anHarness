// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.AlertEvent;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.ExtractedAlert;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.ParseResult;
import com.kex.agent.amis.AmisModels.ParseStatus;
import com.kex.agent.amis.AmisModels.QuarantineItem;
import com.kex.agent.amis.AmisModels.QuarantineStatus;
import com.kex.agent.amis.AmisModels.RawNotification;
import com.kex.agent.amis.AmisModels.RawStoragePolicy;
import com.kex.agent.amis.AmisModels.ReplayJob;
import com.kex.agent.amis.AmisModels.ReplayJobStatus;
import com.kex.agent.amis.AmisModels.ReplayMode;

/**
 * Moteur de replay borné, idempotent et annulable de la quarantaine AMIS (§13.2) :
 * <ul>
 *   <li>critères bornés : fenêtre {@code <= 7 jours}, plafond {@code maxItems <= 10 000},
 *       {@code parserId} + {@code parserVersion} explicites, motif obligatoire ;</li>
 *   <li>quota : au plus un job {@code APPLY} actif par locataire ;</li>
 *   <li>mode {@code DRY_RUN} sans mutation ni événement, et mode {@code APPLY} produisant des
 *       événements d'origine {@link EventOrigin#REPLAY} protégés par la garde anti-désordre (§10.2)
 *       — un replay ne peut jamais rouvrir une alerte résolue plus récemment ni écraser une
 *       transition plus récente ;</li>
 *   <li>supporte l'annulation auditée.</li>
 * </ul>
 */
public final class AmisReplayService {

    public static final int DEFAULT_MAX_ITEMS = 1_000;
    public static final int HARD_MAX_ITEMS = 10_000;
    public static final Duration MAX_WINDOW = Duration.ofDays(7);

    public record CreateReplayJobCommand(
            ReplayMode mode,
            String sourceId,
            String structureHash,
            List<String> quarantineIds,
            Instant fromTime,
            Instant toTime,
            String parserId,
            String parserVersion,
            Integer maxItems,
            String reason) {}

    private final AmisStore store;
    private final ParserRegistry parserRegistry;
    private final DeclarativeParserService declarativeParsers;
    private final CanonicalNormalizer normalizer;
    private final AlertLifecycleService lifecycle;
    private final AmisSecretStore secretStore;
    private final AmisAuditService audit;
    private final AmisMetrics metrics;
    private final ObjectMapper mapper;
    private final Clock clock;

    public AmisReplayService(AmisStore store, ParserRegistry parserRegistry,
                             DeclarativeParserService declarativeParsers, CanonicalNormalizer normalizer,
                             AlertLifecycleService lifecycle, AmisSecretStore secretStore,
                             AmisAuditService audit, AmisMetrics metrics,
                             ObjectMapper mapper, Clock clock) {
        this.store = store;
        this.parserRegistry = parserRegistry;
        this.declarativeParsers = declarativeParsers;
        this.normalizer = normalizer;
        this.lifecycle = lifecycle;
        this.secretStore = secretStore;
        this.audit = audit;
        this.metrics = metrics;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** Crée un job borné en état {@code PENDING} (utile pour exécution différée ou test d'annulation). */
    public ReplayJob createJob(String tenantId, String actor, CreateReplayJobCommand cmd) {
        if (cmd == null) {
            throw new IllegalArgumentException("Requête de replay obligatoire");
        }
        if (cmd.mode() == null) {
            throw new IllegalArgumentException("mode (DRY_RUN ou APPLY) obligatoire");
        }
        if (cmd.reason() == null || cmd.reason().isBlank()) {
            throw new IllegalArgumentException("Un motif (reason) est obligatoire pour lancer un replay");
        }
        if (cmd.parserId() == null || cmd.parserId().isBlank()
                || cmd.parserVersion() == null || cmd.parserVersion().isBlank()) {
            throw new IllegalArgumentException("parserId et parserVersion explicites sont obligatoires");
        }
        if (cmd.fromTime() != null && cmd.toTime() != null) {
            if (!cmd.toTime().isAfter(cmd.fromTime())) {
                throw new IllegalArgumentException("Fenêtre de replay invalide : toTime doit être > fromTime");
            }
            if (Duration.between(cmd.fromTime(), cmd.toTime()).compareTo(MAX_WINDOW) > 0) {
                throw new IllegalArgumentException("Fenêtre de replay bornée à 7 jours maximum");
            }
        }
        int maxItems = cmd.maxItems() == null ? DEFAULT_MAX_ITEMS : cmd.maxItems();
        if (maxItems < 1 || maxItems > HARD_MAX_ITEMS) {
            throw new IllegalArgumentException("maxItems doit être compris entre 1 et " + HARD_MAX_ITEMS);
        }
        if (cmd.mode() == ReplayMode.APPLY && store.hasActiveApplyReplay(tenantId)) {
            throw new IllegalStateException("Un job de replay APPLY est déjà actif pour ce locataire");
        }
        // Vérifie que le parseur explicitement demandé existe.
        resolveExplicitParser(tenantId, cmd.parserId(), cmd.parserVersion());

        Instant now = clock.instant();
        ReplayJob job = new ReplayJob(
                UUID.randomUUID().toString(),
                tenantId,
                ReplayJobStatus.PENDING,
                cmd.mode(),
                cmd.sourceId(),
                cmd.structureHash(),
                cmd.quarantineIds(),
                cmd.fromTime(),
                cmd.toTime(),
                cmd.parserId().trim(),
                cmd.parserVersion().trim(),
                cmd.reason().trim(),
                maxItems,
                0, 0, 0, 0,
                actor,
                now,
                now,
                null,
                null);
        store.saveReplayJob(job);
        audit.record(tenantId, actor, "REPLAY_JOB_CREATED", "REPLAY_JOB", job.id(),
                job.reason(), "mode=" + job.mode() + ",parser=" + job.parserId() + "@" + job.parserVersion());
        return job;
    }

    /** Crée puis exécute immédiatement le job borné de façon synchrone et idempotente. */
    public ReplayJob createAndRun(String tenantId, String actor, CreateReplayJobCommand cmd) {
        ReplayJob created = createJob(tenantId, actor, cmd);
        return executeJob(tenantId, created.id());
    }

    public ReplayJob executeJob(String tenantId, String jobId) {
        ReplayJob cur = store.findReplayJob(tenantId, jobId)
                .orElseThrow(() -> new NoSuchElementException("Job de replay introuvable : " + jobId));
        if (cur.status() == ReplayJobStatus.CANCELLED || cur.status() == ReplayJobStatus.COMPLETED) {
            return cur;
        }
        AlertPayloadParser parser = resolveExplicitParser(tenantId, cur.parserId(), cur.parserVersion());
        Instant startedAt = clock.instant();
        ReplayJob running = updateProgress(cur, ReplayJobStatus.RUNNING, 0, 0, 0, 0, startedAt, null, null);
        store.saveReplayJob(running);

        List<QuarantineItem> targets = selectTargets(tenantId, cur);
        int processed = 0;
        int succeeded = 0;
        int failed = 0;
        int skipped = 0;

        for (QuarantineItem item : targets) {
            // Vérification d'annulation avant chaque élément.
            Optional<ReplayJob> latest = store.findReplayJob(tenantId, jobId);
            if (latest.isPresent() && latest.get().status() == ReplayJobStatus.CANCELLED) {
                metrics.recordReplayJob(tenantId, cur.mode().name().toLowerCase(), "cancelled");
                return latest.get();
            }
            processed++;
            try {
                Optional<RawNotification> rawOpt = store.findNotification(tenantId, item.rawNotificationId());
                Optional<MonitoringSource> sourceOpt = store.findSourceById(tenantId, item.sourceId());
                if (rawOpt.isEmpty() || sourceOpt.isEmpty()) {
                    failed++;
                    continue;
                }
                RawNotification raw = rawOpt.get();
                MonitoringSource source = sourceOpt.get();
                String payloadText = raw.storagePolicy() == RawStoragePolicy.ENCRYPTED_RAW
                        ? secretStore.decryptPayload(raw.storedPayload())
                        : raw.storedPayload();
                JsonNode parsedJson = mapper.readTree(payloadText);

                ParseResult res = parser.parse(parsedJson,
                        new AlertPayloadParser.ParseContext(source, source.maxAlertsPerPayload()));
                if (res.status() == ParseStatus.FAILED || res.extracted().isEmpty()) {
                    failed++;
                    continue;
                }

                if (cur.mode() == ReplayMode.DRY_RUN) {
                    succeeded++;
                    continue;
                }

                Map<String, String> linkedExt = resolveLinkedExternalLabels(source);
                int appliedEvents = 0;
                int skippedEvents = 0;
                for (ExtractedAlert ex : res.extracted()) {
                    if (ex.watchdog()) continue;
                    CanonicalNormalizer.NormalizedAlert norm = normalizer.normalize(
                            source, linkedExt, ex, raw.receivedAt(), EventOrigin.REPLAY);
                    Optional<AlertEvent> ev = lifecycle.applyTransition(
                            source, raw, norm, parser.parserId(), parser.parserVersion(), EventOrigin.REPLAY);
                    if (ev.isPresent()) {
                        appliedEvents++;
                    } else {
                        skippedEvents++;
                    }
                }
                if (appliedEvents > 0 || skippedEvents > 0) {
                    if (appliedEvents > 0) {
                        succeeded++;
                    } else {
                        skipped++;
                    }
                    // Clôture l'élément de quarantaine en REPLAYED sans effacer l'historique.
                    store.saveQuarantine(new QuarantineItem(
                            item.id(), item.tenantId(), item.sourceId(), item.sourceKey(),
                            item.rawNotificationId(), item.reason(), QuarantineStatus.REPLAYED,
                            item.structureHash(), item.detectorVersion(), item.attemptedParsers(),
                            item.errorMessage(), item.attempts() + 1, item.createdAt(),
                            clock.instant(), item.dismissedBy(), item.dismissReason()));
                } else {
                    skipped++;
                }
            } catch (Exception ex) {
                failed++;
            }
        }

        Instant finishedAt = clock.instant();
        ReplayJob done = updateProgress(running, ReplayJobStatus.COMPLETED,
                processed, succeeded, failed, skipped, finishedAt, finishedAt, null);
        store.saveReplayJob(done);
        metrics.recordReplayJob(tenantId, cur.mode().name().toLowerCase(), "completed");
        return done;
    }

    public ReplayJob cancel(String tenantId, String actor, String jobId) {
        ReplayJob cur = store.findReplayJob(tenantId, jobId)
                .orElseThrow(() -> new NoSuchElementException("Job de replay introuvable : " + jobId));
        if (cur.status() != ReplayJobStatus.PENDING && cur.status() != ReplayJobStatus.RUNNING) {
            throw new IllegalStateException("Impossible d'annuler un job déjà terminé (" + cur.status() + ")");
        }
        Instant now = clock.instant();
        ReplayJob cancelled = updateProgress(cur, ReplayJobStatus.CANCELLED,
                cur.processed(), cur.succeeded(), cur.failed(), cur.skipped(), now, now, "Annulé par " + actor);
        store.saveReplayJob(cancelled);
        audit.record(tenantId, actor, "REPLAY_JOB_CANCELLED", "REPLAY_JOB", jobId, null, null);
        metrics.recordReplayJob(tenantId, cur.mode().name().toLowerCase(), "cancelled");
        return cancelled;
    }

    public Optional<ReplayJob> findJob(String tenantId, String jobId) {
        return store.findReplayJob(tenantId, jobId);
    }

    public List<ReplayJob> listJobs(String tenantId, int limit) {
        return store.listReplayJobs(tenantId, limit);
    }

    private AlertPayloadParser resolveExplicitParser(String tenantId, String parserId, String parserVersion) {
        if (declarativeParsers != null) {
            Optional<AlertPayloadParser> decl = declarativeParsers.findCompiledVersion(tenantId, parserId, parserVersion);
            if (decl.isPresent()) return decl.get();
        }
        Optional<AlertPayloadParser> builtIn = parserRegistry.findById(parserId)
                .filter(p -> parserVersion == null || parserVersion.isBlank()
                        || p.parserVersion().equals(parserVersion));
        return builtIn.orElseThrow(() -> new NoSuchElementException(
                "Parseur introuvable : " + parserId + "@" + parserVersion));
    }

    private List<QuarantineItem> selectTargets(String tenantId, ReplayJob job) {
        List<QuarantineItem> open = store.listQuarantine(tenantId, QuarantineStatus.OPEN, null, job.maxItems() * 2);
        Set<String> explicitIds = job.quarantineIds().isEmpty() ? Set.of() : Set.copyOf(job.quarantineIds());
        List<QuarantineItem> selected = new ArrayList<>();
        for (QuarantineItem q : open) {
            if (selected.size() >= job.maxItems()) break;
            if (!explicitIds.isEmpty() && !explicitIds.contains(q.id())) continue;
            if (job.sourceId() != null && !job.sourceId().isBlank() && !job.sourceId().equals(q.sourceId())) continue;
            if (job.structureHash() != null && !job.structureHash().isBlank()
                    && !job.structureHash().equals(q.structureHash())) continue;
            if (job.fromTime() != null && q.createdAt().isBefore(job.fromTime())) continue;
            if (job.toTime() != null && q.createdAt().isAfter(job.toTime())) continue;
            selected.add(q);
        }
        return selected;
    }

    private Map<String, String> resolveLinkedExternalLabels(MonitoringSource source) {
        if (source.linkedPrometheusSourceId() == null || source.linkedPrometheusSourceId().isBlank()) {
            return Map.of();
        }
        return store.findSourceById(source.tenantId(), source.linkedPrometheusSourceId())
                .map(MonitoringSource::externalLabels)
                .orElse(Map.of());
    }

    private static ReplayJob updateProgress(ReplayJob j, ReplayJobStatus st, int processed, int succeeded,
                                            int failed, int skipped, Instant updatedAt, Instant finishedAt,
                                            String lastError) {
        return new ReplayJob(
                j.id(), j.tenantId(), st, j.mode(), j.sourceId(), j.structureHash(), j.quarantineIds(),
                j.fromTime(), j.toTime(), j.parserId(), j.parserVersion(), j.reason(), j.maxItems(),
                processed, succeeded, failed, skipped, j.createdBy(), j.createdAt(), updatedAt,
                finishedAt, lastError);
    }
}
