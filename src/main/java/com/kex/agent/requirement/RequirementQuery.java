// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.requirement;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Traduit une ENF {@code data_source: prometheus} en requête PromQL. Un vocabulaire fermé, écrit ici :
 * un manifeste nomme une métrique ({@code http_error_rate}), il ne fournit jamais de PromQL. Ce qu'un
 * dépôt déclare ne choisit donc ni la série lue ni le coût de la requête, et une ENF hors vocabulaire
 * est refusée avec sa raison plutôt qu'approchée par une autre mesure.
 *
 * <p>Les noms sont ceux de Micrometer (Spring Boot, Quarkus) ; pour HTTP, à défaut, ceux des
 * conventions OpenTelemetry (ASP.NET Core). L'opérateur {@code or} prend la première famille présente.
 *
 * @param promql  la mesure, agrégée en une seule série
 * @param samples le nombre d'événements sur la fenêtre, pour {@code min_coverage.min_messages} ;
 *                {@code null} quand la mesure n'en compte pas
 * @param scale   du résultat de la requête vers l'unité de l'ENF
 * @param hint    ce qui manque d'ordinaire quand la série est absente
 * @param refusal pourquoi l'ENF n'est pas traduisible, sinon {@code null}
 */
record RequirementQuery(String promql, String samples, double scale, String hint, String refusal) {

    static final String SOURCE = "prometheus";

    private static final Pattern WINDOW = Pattern.compile("[1-9][0-9]{0,5}[smhd]");
    private static final Map<String, Double> RATIO = Map.of("ratio", 1d, "%", 100d);
    private static final Map<String, Double> TIME = Map.of("s", 1d, "ms", 1000d);
    private static final Map<String, Double> COUNT = Map.of("count", 1d);
    private static final Map<String, String> QUANTILES = Map.of("p50", "0.5", "p90", "0.9", "p95", "0.95", "p99", "0.99");
    /** Sondes et collecte : elles répondent toujours vite et bien, et masqueraient les vraies requêtes. */
    private static final String TECHNICAL_ROUTES = "/(actuator|q|health|metrics)(/.*)?";
    private static final String HTTP_HINT = "aucune requête sur la fenêtre, ou métriques HTTP non collectées";

    /** Ce que le vocabulaire accepte ; la même table est dans la documentation de MyArchitect. */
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

    record Accepted(Set<String> units, Set<String> aggregations) {
    }

    static RequirementQuery of(String componentId, JsonNode nfr, PrometheusProperties properties) {
        String metric = lower(nfr, "metric");
        Accepted accepted = VOCABULARY.get(metric);
        if (accepted == null) {
            return refused("la métrique " + metric + " n'est pas lue dans Prometheus ("
                    + String.join(", ", VOCABULARY.keySet()) + ")");
        }
        if ("process".equals(lower(nfr, "scope"))) {
            return refused("portée process : Prometheus mesure un composant, pas un processus métier");
        }
        String unit = lower(nfr, "unit");
        if (!accepted.units().contains(unit)) {
            return refused("unité " + unit + " : " + metric + " se mesure en " + sorted(accepted.units()));
        }
        String aggregation = lower(nfr, "aggregation");
        if (!accepted.aggregations().contains(aggregation)) {
            return refused("agrégation " + aggregation + " : " + metric + " accepte " + sorted(accepted.aggregations()));
        }
        String window = lower(nfr, "window");
        if (!WINDOW.matcher(window).matches()) {
            return refused("fenêtre " + window + " illisible");
        }
        return build(metric, unit, aggregation, "[" + window + "]", window, selector(componentId, properties));
    }

    private static RequirementQuery build(String metric, String unit, String aggregation, String range, String window,
                                          String selector) {
        return switch (metric) {
            case "availability" -> {
                String over = "min".equals(aggregation) ? "min(min_over_time(" : "avg(avg_over_time(";
                yield new RequirementQuery(over + "up{" + selector + "}" + range + "))", null, RATIO.get(unit),
                        "Prometheus ne collecte aucune cible pour ce composant", null);
            }
            case "http_error_rate", "http_latency" -> http(metric, unit, aggregation, range,
                    "http_server_requests_seconds", selector + ",uri!~\"" + TECHNICAL_ROUTES + "\"", "status=~\"5..\"",
                    "http_server_request_duration_seconds", selector + ",http_route!~\"" + TECHNICAL_ROUTES + "\"",
                    "http_response_status_code=~\"5..\"");
            // Un appel sans réponse n'a pas de code : IO_ERROR et CLIENT_ERROR chez Micrometer, error_type chez OpenTelemetry.
            case "outbound_error_rate", "outbound_latency" -> http(metric, unit, aggregation, range,
                    "http_client_requests_seconds", selector, "status=~\"5..|IO_ERROR|CLIENT_ERROR\"",
                    "http_client_request_duration_seconds", selector, "error_type!=\"\",http_response_status_code!~\"4..\"");
            case "scheduled_task_error_rate" -> {
                String series = "tasks_scheduled_execution_seconds_count";
                yield new RequirementQuery(ratio(series, selector, "outcome=\"ERROR\"", range),
                        "sum(increase(" + series + "{" + selector + "}" + range + "))", RATIO.get(unit),
                        "aucun passage sur la fenêtre, ou tâches planifiées non mesurées", null);
            }
            case "db_pool_pending" -> new RequirementQuery(aggregation + "(" + aggregation + "_over_time(hikaricp_connections_pending{"
                    + selector + "}" + range + "))", null, 1, "pool HikariCP non collecté", null);
            case "heap_usage" -> {
                // Micrometer rend -1 pour une zone sans plafond : l'additionner fausserait le total.
                String usage = "sum by (instance) (jvm_memory_used_bytes{" + selector + ",area=\"heap\"})"
                        + " / sum by (instance) (jvm_memory_max_bytes{" + selector + ",area=\"heap\"} > 0)";
                yield new RequirementQuery(aggregation + "(" + aggregation + "_over_time((" + usage + ")[" + window + ":]))",
                        null, RATIO.get(unit), "métriques JVM non collectées", null);
            }
            case "cpu_usage" -> new RequirementQuery(aggregation + "(" + aggregation + "_over_time(process_cpu_usage{"
                    + selector + "}" + range + "))", null, RATIO.get(unit), "métriques du processus non collectées", null);
            case "log_error_count" -> new RequirementQuery("sum(increase(logback_events_total{" + selector
                    + ",level=\"error\"}" + range + ")) or sum(increase(log4j2_events_total{" + selector
                    + ",level=\"error\"}" + range + "))", null, 1, "compteur de journaux non collecté", null);
            default -> throw new IllegalStateException("Métrique du vocabulaire sans requête : " + metric);
        };
    }

    private static RequirementQuery http(String metric, String unit, String aggregation, String range,
                                         String micrometer, String micrometerSelector, String micrometerError,
                                         String otel, String otelSelector, String otelError) {
        String samples = either("sum(increase(" + micrometer + "_count{" + micrometerSelector + "}" + range + "))",
                "sum(increase(" + otel + "_count{" + otelSelector + "}" + range + "))");
        if (metric.endsWith("_error_rate")) {
            return new RequirementQuery(either(ratio(micrometer + "_count", micrometerSelector, micrometerError, range),
                    ratio(otel + "_count", otelSelector, otelError, range)), samples, RATIO.get(unit), HTTP_HINT, null);
        }
        if ("avg".equals(aggregation)) {
            return new RequirementQuery(either(mean(micrometer, micrometerSelector, range), mean(otel, otelSelector, range)),
                    samples, TIME.get(unit), HTTP_HINT, null);
        }
        String quantile = QUANTILES.get(aggregation);
        return new RequirementQuery(either(quantile(quantile, micrometer, micrometerSelector, range),
                quantile(quantile, otel, otelSelector, range)), samples, TIME.get(unit),
                HTTP_HINT + ", ou histogrammes non activés (un centile en a besoin)", null);
    }

    /**
     * Une part d'erreurs. Tant qu'aucune erreur n'a eu lieu, sa série n'existe pas : {@code vector(0)}
     * la remplace, et seul le dénominateur prouve que la mesure existe.
     */
    private static String ratio(String series, String selector, String error, String range) {
        return "(sum(rate(" + series + "{" + selector + "," + error + "}" + range + ")) or vector(0)) / sum(rate("
                + series + "{" + selector + "}" + range + "))";
    }

    private static String mean(String series, String selector, String range) {
        return "sum(rate(" + series + "_sum{" + selector + "}" + range + ")) / sum(rate(" + series + "_count{" + selector
                + "}" + range + "))";
    }

    private static String quantile(String quantile, String series, String selector, String range) {
        return "histogram_quantile(" + quantile + ", sum by (le) (rate(" + series + "_bucket{" + selector + "}" + range + ")))";
    }

    private static String either(String first, String second) {
        return "(" + first + ") or (" + second + ")";
    }

    static String selector(String componentId, PrometheusProperties properties) {
        Map<String, String> matchers = new TreeMap<>(properties.labels());
        Map<String, String> declared = properties.components().get(componentId);
        if (declared == null) {
            matchers.put(properties.componentLabel(), componentId);
        } else {
            matchers.putAll(declared);
        }
        return matchers.entrySet().stream().map(m -> m.getKey() + "=\"" + escape(m.getValue()) + "\"")
                .collect(Collectors.joining(","));
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    private static RequirementQuery refused(String reason) {
        return new RequirementQuery(null, null, 1, null, reason);
    }

    private static String sorted(Set<String> values) {
        return String.join(" ou ", List.copyOf(new java.util.TreeSet<>(values)));
    }

    private static String lower(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.textValue().strip().toLowerCase(Locale.ROOT) : "";
    }
}
