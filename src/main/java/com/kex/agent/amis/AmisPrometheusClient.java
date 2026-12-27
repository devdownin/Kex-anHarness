// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

/**
 * Connecteur HTTP Prometheus multi-instance AMIS (§5) :
 * <ul>
 *   <li>{@code Redirect.NEVER} + validation SSRF {@link AmisEndpointValidator} à chaque appel ;</li>
 *   <li>{@code POST application/x-www-form-urlencoded} pour {@code /api/v1/query} et
 *       {@code /api/v1/query_range} ;</li>
 *   <li>jamais {@code /api/v1/status/config} ;</li>
 *   <li>disjoncteur Resilience4j isolé par source ({@code amis-prom-<tenant>-<sourceKey>}),
 *       bulkhead de concurrence (4 appels simultanés) et backoff exponentiel avec jitter uniquement
 *       sur erreurs transitoires ;</li>
 *   <li>traduction honnête des valeurs {@code NaN}/{@code +Inf}/{@code -Inf} en absence de mesure
 *       et signalement explicite {@code truncated = true} au-delà de {@code maxSeries} ou 4 MiB.</li>
 * </ul>
 */
public final class AmisPrometheusClient {

    public static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CONCURRENT_PER_SOURCE = 4;
    private static final int MAX_RETRIES = 2;

    public static final class UnavailableException extends RuntimeException {
        private final String errorCategory;

        public UnavailableException(String errorCategory, String message, Throwable cause) {
            super(message, cause);
            this.errorCategory = errorCategory;
        }

        public String errorCategory() {
            return errorCategory;
        }
    }

    public record ConnectionTestResult(
            boolean reachable,
            String version,
            long latencyMs,
            String errorCategory,
            String detail) {}

    public record InstantSeries(Map<String, String> metric, OptionalDouble value, Instant timestamp) {
        public InstantSeries {
            metric = metric == null ? Map.of() : Map.copyOf(metric);
        }
    }

    public record InstantQueryResult(
            List<InstantSeries> series,
            boolean truncated,
            List<String> warnings) {
        public InstantQueryResult {
            series = series == null ? List.of() : List.copyOf(series);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public record RangePoint(Instant timestamp, OptionalDouble value) {}

    public record RangeSeries(Map<String, String> metric, List<RangePoint> points) {
        public RangeSeries {
            metric = metric == null ? Map.of() : Map.copyOf(metric);
            points = points == null ? List.of() : List.copyOf(points);
        }
    }

    public record RangeQueryResult(
            List<RangeSeries> series,
            boolean truncated,
            List<String> warnings) {
        public RangeQueryResult {
            series = series == null ? List.of() : List.copyOf(series);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    public record PullAlert(
            String state,
            Map<String, String> labels,
            Map<String, String> annotations,
            Instant activeAt,
            String value) {
        public PullAlert {
            labels = labels == null ? Map.of() : Map.copyOf(labels);
            annotations = annotations == null ? Map.of() : Map.copyOf(annotations);
        }

        public boolean isFiring() {
            return "firing".equalsIgnoreCase(state);
        }

        public boolean isPending() {
            return "pending".equalsIgnoreCase(state);
        }
    }

    public record PullAlertsResult(List<PullAlert> alerts, List<String> warnings) {
        public PullAlertsResult {
            alerts = alerts == null ? List.of() : List.copyOf(alerts);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    private final HttpClient http;
    private final AmisEndpointValidator validator;
    private final ObjectMapper mapper;
    private final AmisMetrics metrics;
    private final Clock clock;
    private final CircuitBreakerRegistry cbRegistry;
    private final Map<String, Semaphore> bulkheads = new ConcurrentHashMap<>();
    private final Map<String, String> outboundTokens = new ConcurrentHashMap<>();

    public AmisPrometheusClient(AmisEndpointValidator validator, ObjectMapper mapper,
                                AmisMetrics metrics, Clock clock) {
        this(HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(5))
                        .build(),
                validator, mapper, metrics, clock);
    }

    AmisPrometheusClient(HttpClient http, AmisEndpointValidator validator, ObjectMapper mapper,
                         AmisMetrics metrics, Clock clock) {
        this.http = http;
        this.validator = validator;
        this.mapper = mapper;
        this.metrics = metrics;
        this.clock = clock;
        this.cbRegistry = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(50f)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(2)
                .build());
    }

    /** Enregistre un bearer sortant pour un {@code authProfileRef} (test ou résolution de secret). */
    public void registerOutboundToken(String authProfileRef, String bearerToken) {
        if (authProfileRef != null && !authProfileRef.isBlank() && bearerToken != null && !bearerToken.isBlank()) {
            outboundTokens.put(authProfileRef, bearerToken);
        }
    }

    public ConnectionTestResult testConnection(MonitoringSource source) {
        Instant started = clock.instant();
        try {
            String base = validatedBaseUrl(source);
            BoundedResponse ready = executeGet(source, base + "/-/ready", "ready", Duration.ofSeconds(5));
            if (ready.statusCode() != 200) {
                return new ConnectionTestResult(false, null, latencyMs(started),
                        classifyStatus(ready.statusCode()), "/-/ready a répondu HTTP " + ready.statusCode());
            }
            String version = null;
            try {
                BoundedResponse info = executeGet(source, base + "/api/v1/status/runtimeinfo",
                        "runtimeinfo", Duration.ofSeconds(5));
                if (info.statusCode() == 200) {
                    JsonNode root = mapper.readTree(info.body());
                    JsonNode v = root.path("data").path("version");
                    if (v.isTextual() && !v.asText().isBlank()) version = v.asText();
                }
            } catch (Exception ignored) {
                // runtimeinfo peut être désactivé derrière un proxy : /-/ready suffit
            }
            return new ConnectionTestResult(true, version, latencyMs(started), null, "Prometheus prêt");
        } catch (UnavailableException ex) {
            return new ConnectionTestResult(false, null, latencyMs(started), ex.errorCategory(), ex.getMessage());
        } catch (AmisEndpointValidator.SecurityException ex) {
            return new ConnectionTestResult(false, null, latencyMs(started), "SSRF", ex.getMessage());
        }
    }

    public InstantQueryResult queryInstant(MonitoringSource source, PromqlGuard.ValidatedQuery validated) {
        String base = validatedBaseUrl(source);
        String form = "query=" + encode(validated.promql())
                + "&timeout=" + validated.timeout().toSeconds() + "s";
        BoundedResponse resp = executePost(source, base + "/api/v1/query", "query", form, validated.timeout());
        JsonNode root = parseSuccessEnvelope(resp, "query");
        List<String> warnings = extractWarnings(root);
        JsonNode result = root.path("data").path("result");
        boolean truncated = resp.truncated();
        List<InstantSeries> out = new ArrayList<>();
        if (result.isArray()) {
            for (JsonNode item : result) {
                if (out.size() >= validated.maxSeries()) {
                    truncated = true;
                    break;
                }
                Map<String, String> metric = stringMap(item.get("metric"));
                JsonNode valPair = item.get("value");
                Instant ts = parsePromTimestamp(valPair == null ? null : valPair.get(0));
                OptionalDouble val = parsePromValue(valPair == null ? null : valPair.get(1));
                out.add(new InstantSeries(metric, val, ts));
            }
        }
        return new InstantQueryResult(out, truncated, warnings);
    }

    public RangeQueryResult queryRange(MonitoringSource source, PromqlGuard.ValidatedRangeQuery validated) {
        String base = validatedBaseUrl(source);
        String form = "query=" + encode(validated.promql())
                + "&start=" + validated.start().getEpochSecond()
                + "&end=" + validated.end().getEpochSecond()
                + "&step=" + validated.step().toSeconds() + "s"
                + "&timeout=" + validated.timeout().toSeconds() + "s";
        BoundedResponse resp = executePost(source, base + "/api/v1/query_range", "query_range",
                form, validated.timeout());
        JsonNode root = parseSuccessEnvelope(resp, "query_range");
        List<String> warnings = extractWarnings(root);
        JsonNode result = root.path("data").path("result");
        boolean truncated = resp.truncated();
        List<RangeSeries> out = new ArrayList<>();
        if (result.isArray()) {
            for (JsonNode item : result) {
                if (out.size() >= validated.maxSeries()) {
                    truncated = true;
                    break;
                }
                Map<String, String> metric = stringMap(item.get("metric"));
                List<RangePoint> points = new ArrayList<>();
                JsonNode values = item.get("values");
                if (values != null && values.isArray()) {
                    for (JsonNode pair : values) {
                        points.add(new RangePoint(parsePromTimestamp(pair.get(0)), parsePromValue(pair.get(1))));
                    }
                }
                out.add(new RangeSeries(metric, points));
            }
        }
        return new RangeQueryResult(out, truncated, warnings);
    }

    public PullAlertsResult fetchAlerts(MonitoringSource source) {
        String base = validatedBaseUrl(source);
        BoundedResponse resp = executeGet(source, base + "/api/v1/alerts", "alerts", PromqlGuard.DEFAULT_TIMEOUT);
        JsonNode root = parseSuccessEnvelope(resp, "alerts");
        List<String> warnings = extractWarnings(root);
        JsonNode alertsNode = root.path("data").path("alerts");
        List<PullAlert> out = new ArrayList<>();
        if (alertsNode.isArray()) {
            for (JsonNode a : alertsNode) {
                String state = a.path("state").asText("");
                Map<String, String> labels = stringMap(a.get("labels"));
                Map<String, String> annotations = stringMap(a.get("annotations"));
                Instant activeAt = parseIsoOrNull(a.path("activeAt").asText(null));
                String val = a.has("value") && !a.get("value").isNull() ? a.get("value").asText() : null;
                out.add(new PullAlert(state, labels, annotations, activeAt, val));
            }
        }
        return new PullAlertsResult(out, warnings);
    }

    public List<String> fetchLabels(MonitoringSource source) {
        String base = validatedBaseUrl(source);
        BoundedResponse resp = executeGet(source, base + "/api/v1/labels", "labels", PromqlGuard.DEFAULT_TIMEOUT);
        JsonNode root = parseSuccessEnvelope(resp, "labels");
        List<String> out = new ArrayList<>();
        JsonNode data = root.path("data");
        if (data.isArray()) {
            for (JsonNode n : data) {
                if (n.isTextual()) out.add(n.asText());
            }
        }
        return out;
    }

    public JsonNode fetchRawEndpoint(MonitoringSource source, String endpointPath, String metricLabel) {
        String base = validatedBaseUrl(source);
        BoundedResponse resp = executeGet(source, base + endpointPath, metricLabel, PromqlGuard.DEFAULT_TIMEOUT);
        return parseSuccessEnvelope(resp, metricLabel).path("data");
    }

    private String validatedBaseUrl(MonitoringSource source) {
        if (source.baseUrl() == null || source.baseUrl().isBlank()) {
            throw new UnavailableException("CONFIG", "baseUrl absent sur la source " + source.sourceKey(), null);
        }
        URI uri = validator.validate(source.baseUrl());
        String s = uri.toString();
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private BoundedResponse executeGet(MonitoringSource source, String url, String endpoint, Duration timeout) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).timeout(timeout).GET();
        attachAuth(source, req);
        return executeWithResilience(source, endpoint, req.build());
    }

    private BoundedResponse executePost(MonitoringSource source, String url, String endpoint,
                                        String formBody, Duration timeout) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8));
        attachAuth(source, req);
        return executeWithResilience(source, endpoint, req.build());
    }

    private void attachAuth(MonitoringSource source, HttpRequest.Builder req) {
        String ref = source.authProfileRef();
        if (ref != null && outboundTokens.containsKey(ref)) {
            req.header("Authorization", "Bearer " + outboundTokens.get(ref));
        }
    }

    private BoundedResponse executeWithResilience(MonitoringSource source, String endpoint, HttpRequest request) {
        String cbName = "amis-prom-" + source.tenantId() + "-" + source.sourceKey();
        CircuitBreaker cb = cbRegistry.circuitBreaker(cbName);
        Semaphore bulkhead = bulkheads.computeIfAbsent(cbName, ignored -> new Semaphore(MAX_CONCURRENT_PER_SOURCE));

        if (!bulkhead.tryAcquire()) {
            metrics.recordPrometheusRequest(source.tenantId(), source.sourceKey(), endpoint, "bulkhead_full", null);
            throw new UnavailableException("BULKHEAD", "Concurrence maximale atteinte pour " + source.sourceKey(), null);
        }
        Instant started = clock.instant();
        try {
            return cb.executeSupplier(() -> sendWithRetry(source, endpoint, request, started));
        } catch (CallNotPermittedException ex) {
            metrics.recordPrometheusRequest(source.tenantId(), source.sourceKey(), endpoint, "circuit_open",
                    Duration.between(started, clock.instant()));
            throw new UnavailableException("CIRCUIT_OPEN", "Disjoncteur ouvert pour " + source.sourceKey(), ex);
        } finally {
            bulkhead.release();
        }
    }

    private BoundedResponse sendWithRetry(MonitoringSource source, String endpoint,
                                          HttpRequest request, Instant started) {
        UnavailableException lastTransient = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            try {
                HttpResponse<InputStream> resp = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
                int code = resp.statusCode();
                BoundedResponse bounded = readBounded(code, resp.body(), MAX_RESPONSE_BYTES);
                if (code >= 200 && code < 300) {
                    metrics.recordPrometheusRequest(source.tenantId(), source.sourceKey(), endpoint, "ok",
                            Duration.between(started, clock.instant()));
                    return bounded;
                }
                // Erreurs permanentes (400/401/403/404/422) : jamais réessayées (§5.4)
                if (code >= 400 && code < 500 && code != 429) {
                    metrics.recordPrometheusRequest(source.tenantId(), source.sourceKey(), endpoint, "http_" + code,
                            Duration.between(started, clock.instant()));
                    throw new UnavailableException(classifyStatus(code),
                            "Prometheus a répondu HTTP " + code + " sur " + endpoint, null);
                }
                lastTransient = new UnavailableException(classifyStatus(code),
                        "Prometheus erreur transitoire HTTP " + code + " sur " + endpoint, null);
            } catch (IOException ex) {
                lastTransient = new UnavailableException("TIMEOUT",
                        "Prometheus injoignable (" + source.sourceKey() + ") : " + ex.getMessage(), ex);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new UnavailableException("INTERRUPTED", "Appel Prometheus interrompu", ex);
            }
            if (attempt < MAX_RETRIES) {
                backoffWithJitter(attempt);
            }
        }
        metrics.recordPrometheusRequest(source.tenantId(), source.sourceKey(), endpoint, "error",
                Duration.between(started, clock.instant()));
        throw lastTransient;
    }

    private JsonNode parseSuccessEnvelope(BoundedResponse resp, String endpoint) {
        try {
            JsonNode root = mapper.readTree(resp.body());
            if (root == null || !"success".equals(root.path("status").asText())) {
                String err = root == null ? "réponse vide" : root.path("error").asText("status != success");
                throw new UnavailableException("PARSE", "Enveloppe Prometheus en échec sur " + endpoint + " : " + err, null);
            }
            return root;
        } catch (IOException ex) {
            throw new UnavailableException("PARSE", "Réponse JSON Prometheus illisible sur " + endpoint, ex);
        }
    }

    private static BoundedResponse readBounded(int statusCode, InputStream stream, int maxBytes) throws IOException {
        if (stream == null) return new BoundedResponse(statusCode, new byte[0], false);
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            boolean truncated = false;
            int n;
            while ((n = in.read(buf)) >= 0) {
                int remaining = maxBytes - total;
                if (remaining <= 0) {
                    truncated = true;
                    break;
                }
                int toWrite = Math.min(n, remaining);
                out.write(buf, 0, toWrite);
                total += toWrite;
                if (toWrite < n) {
                    truncated = true;
                    break;
                }
            }
            return new BoundedResponse(statusCode, out.toByteArray(), truncated);
        }
    }

    private record BoundedResponse(int statusCode, byte[] body, boolean truncated) {}

    static OptionalDouble parsePromValue(JsonNode node) {
        if (node == null || node.isNull()) return OptionalDouble.empty();
        String text = node.asText("").trim();
        if (text.isEmpty() || text.equalsIgnoreCase("NaN") || text.endsWith("Inf")) {
            return OptionalDouble.empty();
        }
        try {
            double v = Double.parseDouble(text);
            return Double.isFinite(v) ? OptionalDouble.of(v) : OptionalDouble.empty();
        } catch (NumberFormatException ex) {
            return OptionalDouble.empty();
        }
    }

    private static Instant parsePromTimestamp(JsonNode node) {
        if (node == null || !node.isNumber()) return null;
        double epochSeconds = node.asDouble();
        long sec = (long) epochSeconds;
        long nanos = (long) ((epochSeconds - sec) * 1_000_000_000.0);
        return Instant.ofEpochSecond(sec, nanos);
    }

    private static Instant parseIsoOrNull(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            return Instant.parse(text.trim());
        } catch (Exception ex) {
            return null;
        }
    }

    private static List<String> extractWarnings(JsonNode root) {
        JsonNode w = root.get("warnings");
        if (w == null || !w.isArray()) return List.of();
        List<String> out = new ArrayList<>();
        for (JsonNode item : w) {
            if (item.isTextual()) out.add(item.asText());
        }
        return out;
    }

    private static Map<String, String> stringMap(JsonNode node) {
        if (node == null || !node.isObject()) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = node.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (e.getValue() != null && !e.getValue().isNull()) {
                out.put(e.getKey(), e.getValue().asText());
            }
        }
        return out;
    }

    private static String classifyStatus(int code) {
        if (code == 401 || code == 403) return "AUTH";
        if (code >= 500) return "HTTP_5XX";
        return "HTTP_" + code;
    }

    private static void backoffWithJitter(int attempt) {
        long baseMs = 50L * (1L << attempt);
        long jitter = ThreadLocalRandom.current().nextLong(0, 30L);
        try {
            Thread.sleep(baseMs + jitter);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private long latencyMs(Instant started) {
        return Math.max(0L, Duration.between(started, clock.instant()).toMillis());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
