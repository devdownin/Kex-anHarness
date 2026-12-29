// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import static com.kex.agent.ui.ToolResultFields.text;

/**
 * Les adresses d'Argos Explorer qui montrent la même chose qu'une vue, pour aller plus loin que la
 * réponse. Construites depuis la configuration et le résultat de l'outil, jamais par le modèle.
 *
 * <p>Un lien n'est proposé que si la page d'Explorer sait rouvrir la même lecture : une recherche par
 * en-tête, qu'elle ne sait pas rejouer, n'en a pas, plutôt qu'un lien qui chercherait autre chose.
 */
@Component
public class ExplorerLinks {

    /** Au-delà, la console refuse l'adresse ({@code externalHref}) : une longue requête SQL n'a pas de lien. */
    static final int MAX_HREF = 2048;

    private final String base;

    public ExplorerLinks(ExplorerUiProperties properties) {
        this.base = properties.baseUrl();
    }

    /** @return l'adresse de la page d'Explorer pour cette vue, ou vide */
    public Optional<String> href(String tool, JsonNode result, Map<String, Object> arguments) {
        if (base.isEmpty() || tool == null) return Optional.empty();
        JsonNode data = result == null ? null : result.get("data");
        String href = switch (tool) {
            case "kex_consumer_lag", "kex_diagnose_consumer", "kex_catch_up_estimate", "kex_consumer_progress",
                 "kex_pending_business_keys" -> topic(text(data, "topic"));
            // Son résultat ne nomme que le groupe : le topic est celui de l'appel.
            case "kex_consumer_lag_trend" -> topic(string(arguments, "topic"));
            case "kex_dlq_diagnosis" -> topic(text(data, "queueTopic"));
            case "kex_topic_activity" -> data != null && data.isArray() && data.size() == 1
                    ? topic(text(data.get(0), "topic")) : null;
            case "kex_trace_key" -> trace(arguments);
            case "kex_sql_query" -> sql(arguments);
            case "kex_cluster_health" -> base + "/cluster";
            case "kex_metric_history", "kex_forecast_metric", "kex_list_predicted_threshold_breaches" -> base + "/metrics";
            default -> null;
        };
        return Optional.ofNullable(href).filter(url -> url.length() <= MAX_HREF);
    }

    /** L'adresse d'un topic, ou {@code null} sans configuration ni nom. */
    public String topic(String name) {
        return base.isEmpty() || name == null || name.isBlank() ? null : base + "/topic/" + encode(name);
    }

    private String trace(Map<String, Object> arguments) {
        String value = string(arguments, "value");
        if (value == null) return null;
        String mode = string(arguments, "mode");
        Map<String, String> query = new LinkedHashMap<>();
        query.put("key", value);
        switch (mode == null ? "ANY" : mode) {
            case "ANY" -> { }
            case "EXACT_KEY" -> query.put("exact", "1");
            case "FIELD" -> {
                if (string(arguments, "path") == null) return null;
                query.put("path", string(arguments, "path"));
            }
            default -> { return null; }
        }
        if (arguments.get("topics") instanceof List<?> topics && !topics.isEmpty()) {
            query.put("topics", String.join(",", topics.stream().map(String::valueOf).toList()));
        }
        if (arguments.get("withinMinutes") instanceof Number minutes) {
            query.put("window", String.valueOf(minutes.longValue()));
        }
        return base + "/stream-flow?" + query(query);
    }

    private String sql(Map<String, Object> arguments) {
        String sql = string(arguments, "sql");
        return sql == null ? null : base + "/query?" + query(Map.of("sql", sql));
    }

    private static String string(Map<String, Object> arguments, String key) {
        return arguments != null && arguments.get(key) instanceof String value && !value.isBlank() ? value : null;
    }

    private static String query(Map<String, String> parameters) {
        List<String> pairs = new ArrayList<>();
        parameters.forEach((key, value) -> pairs.add(key + "=" + encode(value)));
        return String.join("&", pairs);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
