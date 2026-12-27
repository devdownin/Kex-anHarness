// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.SourceType;

/**
 * Façade multi-Prometheus à vocabulaire fermé pour l'évaluation des ENF (§14.5).
 *
 * <p>Aucun PromQL libre n'est accepté sur cette façade : l'appelant nomme une métrique du
 * vocabulaire fermé (10 métriques alignées sur {@code RequirementQuery}), traduite côté serveur,
 * contrôlée et réécrite par {@link PromqlGuard} (injection des {@code enforced_label_matchers}),
 * puis exécutée sur le Prometheus du locataire (en parallèle sur Virtual Threads pour les lots,
 * bornée par un sémaphore de concurrence aligné sur le {@code Bulkhead} par source
 * d'{@link AmisPrometheusClient}). Une série absente, {@code NaN}, {@code ±Inf} ou tronquée n'est
 * jamais assimilée à {@code 0} ni à {@code OK}.
 */
public final class AmisRequirementFacade {

    private static final int MAX_BATCH_CONCURRENCY = 4;

    public enum Outcome {
        MEASURED,
        NO_DATA,
        SOURCE_UNAVAILABLE,
        TRUNCATED,
        REJECTED_BY_GUARD
    }

    public record EvaluationRequest(
            String requirementQueryId,
            String sourceKey,
            String environment,
            String componentId,
            String componentLabel,
            String metric,
            String unit,
            String aggregation,
            String window,
            Map<String, String> extraLabels) {}

    public record EvaluationResult(
            String requirementQueryId,
            String sourceKey,
            Outcome outcome,
            Double value,
            String unit,
            Instant measuredAt,
            boolean truncated,
            List<String> warnings,
            String detail) {
        public EvaluationResult {
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }

    private record Accepted(Set<String> units, Set<String> aggregations) {}

    private record BuiltQuery(String promql, double scale, String hint) {}

    private static final Pattern WINDOW_PATTERN = Pattern.compile("[1-9][0-9]{0,5}[smhd]");
    private static final Pattern LABEL_NAME_PATTERN = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]*");
    private static final String TECHNICAL_ROUTES = "/(actuator|q|health|metrics)(/.*)?";
    private static final Map<String, Double> RATIO = Map.of("ratio", 1d, "%", 100d);
    private static final Map<String, Double> TIME = Map.of("s", 1d, "ms", 1000d);
    private static final Map<String, Double> COUNT = Map.of("count", 1d);
    private static final Map<String, String> QUANTILES = Map.of(
            "p50", "0.5", "p90", "0.9", "p95", "0.95", "p99", "0.99");

    static final Map<String, Accepted> VOCABULARY = java.util.Collections.unmodifiableMap(new TreeMap<>(Map.of(
            "availability", new Accepted(RATIO.keySet(), Set.of("avg", "min")),
            "http_error_rate", new Accepted(RATIO.keySet(), Set.of("ratio")),
            "http_latency", new Accepted(TIME.keySet(), Set.of("p50", "p90", "p95", "p99", "avg")),
            "outbound_error_rate", new Accepted(RATIO.keySet(), Set.of("ratio")),
            "outbound_latency", new Accepted(TIME.keySet(), Set.of("p50", "p90", "p95", "p99", "avg")),
            "scheduled_task_error_rate", new Accepted(RATIO.keySet(), Set.of("ratio")),
            "db_pool_pending", new Accepted(COUNT.keySet(), Set.of("max", "avg")),
            "heap_usage", new Accepted(RATIO.keySet(), Set.of("max", "avg")),
            "cpu_usage", new Accepted(RATIO.keySet(), Set.of("max", "avg")),
            "log_error_count", new Accepted(COUNT.keySet(), Set.of("sum")))));

    private final AmisStore store;
    private final PromqlGuard promqlGuard;
    private final AmisPrometheusClient prometheusClient;
    private final Clock clock;

    public AmisRequirementFacade(AmisStore store, PromqlGuard promqlGuard,
                                 AmisPrometheusClient prometheusClient, Clock clock) {
        this.store = store;
        this.promqlGuard = promqlGuard;
        this.prometheusClient = prometheusClient;
        this.clock = clock;
    }

    public List<EvaluationResult> evaluate(String tenantId, List<EvaluationRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            return List.of();
        }
        if (requests.size() == 1) {
            return List.of(evaluateOne(tenantId, requests.getFirst()));
        }
        List<EvaluationResult> results = new ArrayList<>(requests.size());
        Semaphore permits = new Semaphore(MAX_BATCH_CONCURRENCY);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<EvaluationResult>> futures = new ArrayList<>(requests.size());
            for (EvaluationRequest req : requests) {
                futures.add(executor.submit(() -> {
                    permits.acquire();
                    try {
                        return evaluateOne(tenantId, req);
                    } finally {
                        permits.release();
                    }
                }));
            }
            for (int i = 0; i < futures.size(); i++) {
                EvaluationRequest req = requests.get(i);
                try {
                    results.add(futures.get(i).get());
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    results.add(new EvaluationResult(
                            req == null ? null : req.requirementQueryId(),
                            req == null ? null : req.sourceKey(),
                            Outcome.SOURCE_UNAVAILABLE,
                            null,
                            req == null ? null : req.unit(),
                            clock.instant(),
                            false,
                            List.of(),
                            "Évaluation interrompue"));
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                    results.add(new EvaluationResult(
                            req == null ? null : req.requirementQueryId(),
                            req == null ? null : req.sourceKey(),
                            Outcome.SOURCE_UNAVAILABLE,
                            null,
                            req == null ? null : req.unit(),
                            clock.instant(),
                            false,
                            List.of(),
                            "Erreur d'évaluation : " + cause.getMessage()));
                }
            }
        }
        return results;
    }

    public EvaluationResult evaluateOne(String tenantId, EvaluationRequest req) {
        if (req == null) {
            return rejected(null, null, null, "Requête d'évaluation ENF absente");
        }
        String metric = lower(req.metric());
        Accepted accepted = VOCABULARY.get(metric);
        if (accepted == null) {
            return rejected(req.requirementQueryId(), req.sourceKey(), req.unit(),
                    "Métrique hors vocabulaire fermé : " + req.metric() + " (autorisées : "
                            + String.join(", ", VOCABULARY.keySet()) + ")");
        }
        String unit = lower(req.unit());
        if (!accepted.units().contains(unit)) {
            return rejected(req.requirementQueryId(), req.sourceKey(), req.unit(),
                    "Unité invalide « " + req.unit() + " » pour " + metric);
        }
        String aggregation = lower(req.aggregation());
        if (!accepted.aggregations().contains(aggregation)) {
            return rejected(req.requirementQueryId(), req.sourceKey(), unit,
                    "Agrégation invalide « " + req.aggregation() + " » pour " + metric);
        }
        String window = lower(req.window());
        if (!WINDOW_PATTERN.matcher(window).matches()) {
            return rejected(req.requirementQueryId(), req.sourceKey(), unit,
                    "Fenêtre invalide : " + req.window());
        }
        if (req.componentId() == null || req.componentId().isBlank()) {
            return rejected(req.requirementQueryId(), req.sourceKey(), unit,
                    "componentId obligatoire pour cibler le composant");
        }
        String compLabel = (req.componentLabel() == null || req.componentLabel().isBlank())
                ? "application" : req.componentLabel().trim();
        if (!LABEL_NAME_PATTERN.matcher(compLabel).matches()) {
            return rejected(req.requirementQueryId(), req.sourceKey(), unit,
                    "Nom de label composant invalide : " + compLabel);
        }

        Optional<MonitoringSource> sourceOpt = resolvePrometheusSource(tenantId, req.sourceKey(), req.environment());
        if (sourceOpt.isEmpty()) {
            return new EvaluationResult(req.requirementQueryId(), req.sourceKey(), Outcome.SOURCE_UNAVAILABLE,
                    null, unit, clock.instant(), false, List.of(),
                    "Aucune source PROMETHEUS active trouvée pour ce locataire / sélecteur");
        }
        MonitoringSource source = sourceOpt.get();

        String selector;
        try {
            selector = buildSelector(compLabel, req.componentId().trim(), req.extraLabels());
        } catch (IllegalArgumentException ex) {
            return rejected(req.requirementQueryId(), source.sourceKey(), unit, ex.getMessage());
        }

        BuiltQuery built = buildQuery(metric, unit, aggregation, window, selector);
        PromqlGuard.ValidatedQuery validated;
        try {
            validated = promqlGuard.validateInstant(built.promql(), source.enforcedLabelMatchers(),
                    PromqlGuard.DEFAULT_TIMEOUT, 20);
        } catch (PromqlGuard.PromqlRejectedException ex) {
            return rejected(req.requirementQueryId(), source.sourceKey(), unit, ex.getMessage());
        }

        AmisPrometheusClient.InstantQueryResult queryResult;
        try {
            queryResult = prometheusClient.queryInstant(source, validated);
        } catch (AmisPrometheusClient.UnavailableException | AmisEndpointValidator.SecurityException ex) {
            return new EvaluationResult(req.requirementQueryId(), source.sourceKey(), Outcome.SOURCE_UNAVAILABLE,
                    null, unit, clock.instant(), false, List.of(), ex.getMessage());
        }

        if (queryResult.truncated()) {
            return new EvaluationResult(req.requirementQueryId(), source.sourceKey(), Outcome.TRUNCATED,
                    null, unit, clock.instant(), true, queryResult.warnings(),
                    "Résultat Prometheus tronqué : mesure ENF non concluante");
        }
        if (queryResult.series().isEmpty() || queryResult.series().getFirst().value().isEmpty()) {
            return new EvaluationResult(req.requirementQueryId(), source.sourceKey(), Outcome.NO_DATA,
                    null, unit, clock.instant(), false, queryResult.warnings(), built.hint());
        }

        AmisPrometheusClient.InstantSeries first = queryResult.series().getFirst();
        double scaled = first.value().getAsDouble() * built.scale();
        Instant measuredAt = first.timestamp() != null ? first.timestamp() : clock.instant();
        return new EvaluationResult(req.requirementQueryId(), source.sourceKey(), Outcome.MEASURED,
                scaled, unit, measuredAt, false, queryResult.warnings(), null);
    }

    private Optional<MonitoringSource> resolvePrometheusSource(String tenantId, String sourceKey, String environment) {
        if (sourceKey != null && !sourceKey.isBlank()) {
            return store.findSourceByKey(tenantId, sourceKey.trim())
                    .filter(s -> s.type() == SourceType.PROMETHEUS && s.enabled());
        }
        List<MonitoringSource> candidates = store.listSources(tenantId).stream()
                .filter(s -> s.type() == SourceType.PROMETHEUS && s.enabled())
                .toList();
        if (environment != null && !environment.isBlank()) {
            return candidates.stream()
                    .filter(s -> environment.trim().equalsIgnoreCase(s.environment()))
                    .findFirst();
        }
        return candidates.size() == 1 ? Optional.of(candidates.getFirst()) : Optional.empty();
    }

    private static String buildSelector(String componentLabel, String componentId, Map<String, String> extraLabels) {
        Map<String, String> matchers = new TreeMap<>();
        if (extraLabels != null) {
            for (Map.Entry<String, String> e : extraLabels.entrySet()) {
                if (e.getKey() == null || !LABEL_NAME_PATTERN.matcher(e.getKey()).matches()) {
                    throw new IllegalArgumentException("Nom de label invalide dans extraLabels : " + e.getKey());
                }
                if (e.getValue() == null || e.getValue().isBlank()) {
                    throw new IllegalArgumentException("Valeur de label vide dans extraLabels : " + e.getKey());
                }
                matchers.put(e.getKey(), e.getValue());
            }
        }
        matchers.put(componentLabel, componentId);
        return matchers.entrySet().stream()
                .map(e -> e.getKey() + "=\"" + escape(e.getValue()) + "\"")
                .collect(Collectors.joining(","));
    }

    private static BuiltQuery buildQuery(String metric, String unit, String aggregation,
                                         String window, String selector) {
        String range = "[" + window + "]";
        return switch (metric) {
            case "availability" -> {
                String over = "min".equals(aggregation) ? "min(min_over_time(" : "avg(avg_over_time(";
                yield new BuiltQuery(over + "up{" + selector + "}" + range + "))", RATIO.get(unit),
                        "Prometheus ne collecte aucune cible pour ce composant");
            }
            case "http_error_rate", "http_latency" -> buildHttp(metric, unit, aggregation, range,
                    "http_server_requests_seconds", selector + ",uri!~\"" + TECHNICAL_ROUTES + "\"", "status=~\"5..\"",
                    "http_server_request_duration_seconds", selector + ",http_route!~\"" + TECHNICAL_ROUTES + "\"",
                    "http_response_status_code=~\"5..\"");
            case "outbound_error_rate", "outbound_latency" -> buildHttp(metric, unit, aggregation, range,
                    "http_client_requests_seconds", selector, "status=~\"5..|IO_ERROR|CLIENT_ERROR\"",
                    "http_client_request_duration_seconds", selector, "error_type!=\"\",http_response_status_code!~\"4..\"");
            case "scheduled_task_error_rate" -> new BuiltQuery(
                    ratio("tasks_scheduled_execution_seconds_count", selector, "outcome=\"ERROR\"", range),
                    RATIO.get(unit), "Aucune exécution de tâche planifiée sur la fenêtre");
            case "db_pool_pending" -> new BuiltQuery(
                    aggregation + "(" + aggregation + "_over_time(hikaricp_connections_pending{" + selector + "}" + range + "))",
                    1d, "Métriques HikariCP absentes");
            case "heap_usage" -> {
                String usage = "sum by (instance) (jvm_memory_used_bytes{" + selector + ",area=\"heap\"})"
                        + " / sum by (instance) (jvm_memory_max_bytes{" + selector + ",area=\"heap\"} > 0)";
                yield new BuiltQuery(
                        aggregation + "(" + aggregation + "_over_time((" + usage + ")[" + window + ":]))",
                        RATIO.get(unit), "Métriques mémoire JVM absentes");
            }
            case "cpu_usage" -> new BuiltQuery(
                    aggregation + "(" + aggregation + "_over_time(process_cpu_usage{" + selector + "}" + range + "))",
                    RATIO.get(unit), "Métriques CPU processus absentes");
            case "log_error_count" -> new BuiltQuery(
                    "sum(increase(logback_events_total{" + selector + ",level=\"error\"}" + range + "))"
                            + " or sum(increase(log4j2_events_total{" + selector + ",level=\"error\"}" + range + "))",
                    1d, "Compteur d'erreurs de journaux absent");
            default -> throw new IllegalStateException("Métrique non gérée : " + metric);
        };
    }

    private static BuiltQuery buildHttp(String metric, String unit, String aggregation, String range,
                                        String micrometer, String micrometerSelector, String micrometerError,
                                        String otel, String otelSelector, String otelError) {
        if (metric.endsWith("_error_rate")) {
            return new BuiltQuery(
                    either(ratio(micrometer + "_count", micrometerSelector, micrometerError, range),
                            ratio(otel + "_count", otelSelector, otelError, range)),
                    RATIO.get(unit), "Aucune requête sur la fenêtre ou métriques HTTP absentes");
        }
        if ("avg".equals(aggregation)) {
            return new BuiltQuery(
                    either(mean(micrometer, micrometerSelector, range), mean(otel, otelSelector, range)),
                    TIME.get(unit), "Aucune requête sur la fenêtre ou métriques HTTP absentes");
        }
        String q = QUANTILES.get(aggregation);
        return new BuiltQuery(
                either(quantile(q, micrometer, micrometerSelector, range), quantile(q, otel, otelSelector, range)),
                TIME.get(unit), "Histogrammes HTTP absents ou aucune requête sur la fenêtre");
    }

    private static String ratio(String series, String selector, String error, String range) {
        return "(sum(rate(" + series + "{" + selector + "," + error + "}" + range + ")) or vector(0))"
                + " / sum(rate(" + series + "{" + selector + "}" + range + "))";
    }

    private static String mean(String series, String selector, String range) {
        return "sum(rate(" + series + "_sum{" + selector + "}" + range + "))"
                + " / sum(rate(" + series + "_count{" + selector + "}" + range + "))";
    }

    private static String quantile(String quantile, String series, String selector, String range) {
        return "histogram_quantile(" + quantile + ", sum by (le) (rate(" + series + "_bucket{" + selector + "}" + range + ")))";
    }

    private static String either(String a, String b) {
        return "(" + a + ") or (" + b + ")";
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    private static String lower(String v) {
        return v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
    }

    private static EvaluationResult rejected(String id, String sourceKey, String unit, String detail) {
        return new EvaluationResult(id, sourceKey, Outcome.REJECTED_BY_GUARD, null, unit,
                null, false, List.of(), detail);
    }
}
