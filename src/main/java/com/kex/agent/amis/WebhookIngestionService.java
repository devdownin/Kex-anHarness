// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.EventOrigin;
import com.kex.agent.amis.AmisModels.IngestionRejection;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.NotificationStatus;
import com.kex.agent.amis.AmisModels.RawNotification;
import com.kex.agent.amis.AmisModels.RawStoragePolicy;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.tools.ToolOutputScrubber;

/**
 * Chaîne d'ingestion synchrone des webhooks AMIS (§6) :
 * <ol>
 *   <li>limiteur de débit par IP/endpoint ({@code 429} + {@code Retry-After}) avant auth ;</li>
 *   <li>authentification uniforme anti-énumération ({@code 401} identique pour endpoint inconnu,
 *       source désactivée ou secret/HMAC invalide) ;</li>
 *   <li>vérification {@code Content-Type} ({@code 415}) ;</li>
 *   <li>décompression {@code gzip} bornée anti <em>zip bomb</em> ({@code 413} + registre de rejets) ;</li>
 *   <li>{@code sha256_raw} sur les octets JSON décompressés ;</li>
 *   <li>validation syntaxique JSON avec {@link StreamReadConstraints} (profondeur {@code <= 32},
 *       {@code 400} + registre de rejets sans corps) ;</li>
 *   <li>masquage pré-persistance ({@code SCRUBBED_BEFORE_STORE}) ou chiffrement AES-256-GCM
 *       ({@code ENCRYPTED_RAW}) ;</li>
 *   <li>persistance durable avant {@code 202 Accepted} ({@code 503} en cas d'échec de persistance) ;</li>
 *   <li>détection, parsing (avec {@code overflow_count} accepté en {@code 202}) et cycle de vie.</li>
 * </ol>
 */
public final class WebhookIngestionService {

    public record InboundRequest(
            String endpointId,
            String authorizationHeader,
            String hmacTimestampHeader,
            String hmacSignatureHeader,
            String contentType,
            String contentEncoding,
            String remoteAddr,
            byte[] rawBody) {}

    public record IngestionOutcome(
            int httpStatus,
            String notificationId,
            Instant receivedAt,
            int truncatedBySender,
            int overflowCount,
            String errorCode,
            String detail,
            Integer retryAfterSeconds) {

        public boolean accepted() {
            return httpStatus == 202;
        }
    }

    private static final class TokenBucket {
        double tokens;
        long lastRefillNanos;

        TokenBucket(double capacity, long nowNanos) {
            this.tokens = capacity;
            this.lastRefillNanos = nowNanos;
        }
    }

    private final AmisStore store;
    private final AmisSecretStore secretStore;
    private final SourceRegistryService sourceRegistry;
    private final AlertLifecycleService lifecycle;
    private final AmisAuditService audit;
    private final AmisMetrics metrics;
    private final ToolOutputScrubber scrubber;
    private final AmisProperties properties;
    private final ObjectMapper constrainedMapper;
    private final Clock clock;
    private final Map<String, TokenBucket> rateBuckets = new ConcurrentHashMap<>();

    public WebhookIngestionService(AmisStore store, AmisSecretStore secretStore,
                                   SourceRegistryService sourceRegistry, AlertLifecycleService lifecycle,
                                   AmisAuditService audit, AmisMetrics metrics,
                                   ToolOutputScrubber scrubber, AmisProperties properties,
                                   ObjectMapper baseMapper, Clock clock) {
        this.store = store;
        this.secretStore = secretStore;
        this.sourceRegistry = sourceRegistry;
        this.lifecycle = lifecycle;
        this.audit = audit;
        this.metrics = metrics;
        this.scrubber = scrubber == null ? new ToolOutputScrubber() : scrubber;
        this.properties = properties;
        this.clock = clock;
        this.constrainedMapper = baseMapper.copy();
        this.constrainedMapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(properties.maxJsonDepth())
                .maxStringLength(properties.maxStringLength())
                .maxDocumentLength(properties.maxPayloadBytes())
                .build());
    }

    public IngestionOutcome ingest(InboundRequest req) {
        Instant started = clock.instant();
        String remoteHash = req.remoteAddr() == null ? null : AmisSecretStore.sha256Hex(req.remoteAddr());

        // 1. Limiteur de débit par IP / endpoint avant authentification coûteuse.
        String rateKey = (remoteHash == null ? "anon" : remoteHash) + ":" + req.endpointId();
        if (!allowRate(rateKey, properties.rateLimitPerMinute())) {
            metrics.recordWebhookRequest("_ratelimit", "_ratelimit", 429);
            metrics.recordWebhookRejected("_ratelimit", "_ratelimit", "rate_limit");
            return new IngestionOutcome(429, null, started, 0, 0, "RATE_LIMITED",
                    "Limite de débit dépassée", 60);
        }

        // 2. Authentification uniforme anti-énumération (§6.1 / §6.3).
        Optional<MonitoringSource> sourceOpt = store.findSourceByWebhookEndpointId(req.endpointId());
        if (sourceOpt.isEmpty() || !sourceOpt.get().enabled() || !authenticate(sourceOpt.get(), req)) {
            String tenantForAudit = sourceOpt.map(MonitoringSource::tenantId).orElse("_unknown");
            String sourceIdForAudit = sourceOpt.map(MonitoringSource::id).orElse(req.endpointId());
            String internalCause = sourceOpt.isEmpty() ? "unknown_endpoint"
                    : (!sourceOpt.get().enabled() ? "source_disabled" : "invalid_credentials");
            audit.record(tenantForAudit, "webhook", "WEBHOOK_AUTH_FAILED", "MONITORING_SOURCE",
                    sourceIdForAudit == null ? "" : sourceIdForAudit, internalCause, "remote=" + remoteHash);
            metrics.recordWebhookRequest(tenantForAudit,
                    sourceOpt.map(MonitoringSource::sourceKey).orElse("_unknown"), 401);
            metrics.recordWebhookRejected(tenantForAudit,
                    sourceOpt.map(MonitoringSource::sourceKey).orElse("_unknown"), "unauthorized");
            return new IngestionOutcome(401, null, started, 0, 0, "UNAUTHORIZED",
                    "Authentification requise", null);
        }

        MonitoringSource source = sourceOpt.get();
        int maxBytes = Math.min(source.maxPayloadBytes(), properties.maxPayloadBytes());

        // 3. Vérification Content-Type (§6.2 / §6.3).
        if (!isJsonContentType(req.contentType())) {
            metrics.recordWebhookRequest(source.tenantId(), source.sourceKey(), 415);
            metrics.recordWebhookRejected(source.tenantId(), source.sourceKey(), "unsupported_media_type");
            return new IngestionOutcome(415, null, started, 0, 0, "UNSUPPORTED_MEDIA_TYPE",
                    "Content-Type application/json requis", null);
        }

        // 4. Lecture / décompression bornée anti zip-bomb (§6.2).
        byte[] decompressed;
        try {
            decompressed = readAndDecompressBounded(req.rawBody(), req.contentEncoding(), maxBytes);
        } catch (PayloadTooLargeException ex) {
            recordRejection(source, started, "PAYLOAD_TOO_LARGE", 413, ex.observedBytes(), null, remoteHash);
            return new IngestionOutcome(413, null, started, 0, 0, "PAYLOAD_TOO_LARGE",
                    "Taille maximale dépassée (plafond " + maxBytes + " octets)", null);
        } catch (IOException ex) {
            recordRejection(source, started, "INVALID_ENCODING", 400,
                    req.rawBody() == null ? 0 : req.rawBody().length, null, remoteHash);
            return new IngestionOutcome(400, null, started, 0, 0, "INVALID_ENCODING",
                    "Flux compressé illisible", null);
        }

        // 5. Empreinte SHA-256 sur les octets JSON décompressés (§6.2).
        String sha256Raw = AmisSecretStore.sha256Hex(decompressed);

        // 6. Validation syntaxique JSON + contraintes profondeur/chaîne (§6.2).
        JsonNode root;
        try {
            root = constrainedMapper.readTree(decompressed);
            if (root == null || root.isMissingNode()) {
                throw new IOException("Corps JSON vide");
            }
        } catch (IOException ex) {
            recordRejection(source, started, "INVALID_JSON", 400, decompressed.length, sha256Raw, remoteHash);
            return new IngestionOutcome(400, null, started, 0, 0, "INVALID_JSON",
                    "JSON invalide ou contraintes structurelles dépassées (profondeur max "
                            + properties.maxJsonDepth() + ")", null);
        }

        // 7. Comptage truncatedAlerts & overflowCount (jamais rejeté en 413, §6.2-6.4).
        int truncatedBySender = root.has("truncatedAlerts") && root.get("truncatedAlerts").isIntegralNumber()
                ? Math.max(0, root.get("truncatedAlerts").asInt()) : 0;
        int alertCount = root.has("alerts") && root.get("alerts").isArray() ? root.get("alerts").size() : 0;
        int overflowCount = Math.max(0, alertCount - source.maxAlertsPerPayload());

        // 8. Préparation du stockage brut selon la politique de la source (§11.2 / ADR-AMIS-02).
        String plainJson = new String(decompressed, StandardCharsets.UTF_8);
        String storedPayload;
        List<String> scrubbedFields;
        if (source.rawStoragePolicy() == RawStoragePolicy.ENCRYPTED_RAW) {
            storedPayload = secretStore.encryptPayload(plainJson);
            scrubbedFields = List.of();
        } else {
            ToolOutputScrubber.Result scrubbed = scrubber.scrub(plainJson);
            storedPayload = scrubbed.text();
            scrubbedFields = List.copyOf(scrubbed.masked().keySet());
        }

        // 9. Persistance durable AVANT 202 Accepted (503 en cas d'échec, §6.2-6.3).
        String notificationId = UUID.randomUUID().toString();
        RawNotification notification = new RawNotification(
                notificationId, source.tenantId(), source.id(), source.sourceKey(), started,
                req.contentType(), decompressed.length, sha256Raw, source.rawStoragePolicy(),
                storedPayload, scrubbedFields, truncatedBySender, overflowCount,
                NotificationStatus.RECEIVED, null, null);
        try {
            Instant persistStart = clock.instant();
            store.saveNotification(notification);
            metrics.recordPersistDuration(source.sourceKey(), Duration.between(persistStart, clock.instant()));
        } catch (RuntimeException ex) {
            metrics.recordWebhookRequest(source.tenantId(), source.sourceKey(), 503);
            metrics.recordWebhookRejected(source.tenantId(), source.sourceKey(), "persistence_unavailable");
            return new IngestionOutcome(503, null, started, 0, 0, "PERSISTENCE_UNAVAILABLE",
                    "Persistance durable indisponible", 5);
        }

        if (truncatedBySender > 0) {
            metrics.recordTruncatedAlerts(source.tenantId(), source.sourceKey(), truncatedBySender);
        }
        if (overflowCount > 0) {
            metrics.recordOverflowAlerts(source.tenantId(), source.sourceKey(), overflowCount);
        }

        // 10. Traitement (détection -> parsing -> normalisation -> cycle de vie / quarantaine).
        EventOrigin origin = source.type() == SourceType.ALERTMANAGER
                ? EventOrigin.ALERTMANAGER_PUSH : EventOrigin.WEBHOOK_GENERIC;
        try {
            lifecycle.processNotification(source, notification, root, origin);
        } catch (RuntimeException ex) {
            // La notification est déjà persistée durablement : ne jamais perdre l'acquittement.
            store.saveNotification(new RawNotification(
                    notification.id(), notification.tenantId(), notification.sourceId(), notification.sourceKey(),
                    notification.receivedAt(), notification.contentType(), notification.sizeBytes(),
                    notification.sha256Raw(), notification.storagePolicy(), notification.storedPayload(),
                    notification.scrubbedFields(), notification.truncatedBySender(), notification.overflowCount(),
                    NotificationStatus.FAILED, null, null));
        }

        long latencyMs = Math.max(0L, Duration.between(started, clock.instant()).toMillis());
        sourceRegistry.recordWebhookSuccess(source, latencyMs);
        metrics.recordWebhookRequest(source.tenantId(), source.sourceKey(), 202);
        return new IngestionOutcome(202, notificationId, started, truncatedBySender, overflowCount,
                null, null, null);
    }

    /** Lecture auditée du payload brut conservé (rôle RAW_PAYLOAD_READER uniquement, §14.2). */
    public String readRawPayload(String tenantId, String actor, String notificationId, String reason) {
        RawNotification notification = store.findNotification(tenantId, notificationId)
                .orElseThrow(() -> new IllegalArgumentException("Notification introuvable : " + notificationId));
        if (notification.storagePolicy() == RawStoragePolicy.ENCRYPTED_RAW
                && (reason == null || reason.isBlank())) {
            throw new IllegalArgumentException(
                    "Un motif explicite est obligatoire pour lire un payload ENCRYPTED_RAW");
        }
        audit.record(tenantId, actor, "RAW_PAYLOAD_READ", "RAW_NOTIFICATION", notificationId,
                reason, "policy=" + notification.storagePolicy());
        return notification.storagePolicy() == RawStoragePolicy.ENCRYPTED_RAW
                ? secretStore.decryptPayload(notification.storedPayload())
                : notification.storedPayload();
    }

    private boolean authenticate(MonitoringSource source, InboundRequest req) {
        String endpointId = source.webhookEndpointId();
        if (req.authorizationHeader() != null && !req.authorizationHeader().isBlank()) {
            String auth = req.authorizationHeader().trim();
            if (auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                return secretStore.verifyToken(endpointId, auth.substring(7).trim());
            }
            if (auth.regionMatches(true, 0, "Basic ", 0, 6)) {
                try {
                    String decoded = new String(Base64.getDecoder().decode(auth.substring(6).trim()),
                            StandardCharsets.UTF_8);
                    int sep = decoded.indexOf(':');
                    if (sep >= 0) {
                        return secretStore.verifyToken(endpointId, decoded.substring(sep + 1));
                    }
                } catch (IllegalArgumentException ignored) {
                    return false;
                }
            }
        }
        if (source.type() == SourceType.WEBHOOK_GENERIC
                && req.hmacSignatureHeader() != null && !req.hmacSignatureHeader().isBlank()) {
            return secretStore.verifyHmac(endpointId, req.hmacTimestampHeader(), req.hmacSignatureHeader(),
                    req.rawBody());
        }
        return false;
    }

    private void recordRejection(MonitoringSource source, Instant receivedAt, String reason, int httpStatus,
                                 int sizeBytes, String sha256Raw, String remoteHash) {
        store.saveRejection(new IngestionRejection(
                UUID.randomUUID().toString(), source.tenantId(), source.id(), receivedAt,
                reason, httpStatus, sizeBytes, sha256Raw, remoteHash));
        metrics.recordWebhookRequest(source.tenantId(), source.sourceKey(), httpStatus);
        metrics.recordWebhookRejected(source.tenantId(), source.sourceKey(), reason.toLowerCase(Locale.ROOT));
    }

    private boolean allowRate(String key, int perMinute) {
        long nowNanos = System.nanoTime();
        double capacity = Math.max(1.0, perMinute);
        double refillPerNano = capacity / 60_000_000_000.0;
        TokenBucket bucket = rateBuckets.computeIfAbsent(key, ignored -> new TokenBucket(capacity, nowNanos));
        synchronized (bucket) {
            long elapsed = Math.max(0L, nowNanos - bucket.lastRefillNanos);
            bucket.tokens = Math.min(capacity, bucket.tokens + elapsed * refillPerNano);
            bucket.lastRefillNanos = nowNanos;
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return true;
            }
            return false;
        }
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) return false;
        String base = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return "application/json".equals(base) || base.endsWith("+json");
    }

    private static byte[] readAndDecompressBounded(byte[] raw, String contentEncoding, int maxBytes)
            throws IOException {
        if (raw == null) return new byte[0];
        boolean gzip = contentEncoding != null && contentEncoding.toLowerCase(Locale.ROOT).contains("gzip");
        if (!gzip) {
            if (raw.length > maxBytes) {
                throw new PayloadTooLargeException(raw.length);
            }
            return raw;
        }
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(raw));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new PayloadTooLargeException(total);
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static final class PayloadTooLargeException extends IOException {
        private final int observedBytes;

        PayloadTooLargeException(int observedBytes) {
            super("Payload trop volumineux : " + observedBytes);
            this.observedBytes = observedBytes;
        }

        int observedBytes() {
            return observedBytes;
        }
    }
}
