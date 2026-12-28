// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.kafka;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.kex.agent.investigation.InvestigationEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * Transforme les dépassements de seuils prédits {@code ACTIVE} d'Argos Explorer en
 * pré-investigations dédupliquées en lecture seule dans {@link InvestigationEngine}.
 *
 * <p>Discipline épistémique : un relevé indisponible, tronqué ou à couverture incomplète n'ouvre
 * jamais de pré-investigation ; seuls les seuils explicitement {@code breached=true} et
 * {@code visibility=ACTIVE} sont retenus (jamais {@code SHADOW} ni {@code VISIBLE}).
 */
public class ForecastPreInvestigationService {

    public static final String SOURCE = "argos-explorer-forecast";
    private static final Logger log = LoggerFactory.getLogger(ForecastPreInvestigationService.class);

    public record TriggeredBreach(String seriesId, String investigationId, boolean attached,
                                  String direction, double threshold, long windowEndAt, Instant checkedAt) {
    }

    private final ForecastViewService forecasts;
    private final InvestigationEngine engine;
    private final ForecastPreInvestigationProperties properties;
    private final Clock clock;
    private final AtomicReference<List<TriggeredBreach>> lastRun = new AtomicReference<>(List.of());

    public ForecastPreInvestigationService(ForecastViewService forecasts, InvestigationEngine engine,
                                           ForecastPreInvestigationProperties properties, Clock clock) {
        this.forecasts = forecasts;
        this.engine = engine;
        this.properties = properties;
        this.clock = clock;
    }

    public List<TriggeredBreach> checkNow() {
        return checkNow(properties.tenant());
    }

    public List<TriggeredBreach> checkNow(String tenant) {
        Instant now = clock.instant();
        ForecastViewService.Read read = forecasts.breaches();
        if (read.unavailable() != null || read.truncated() || read.data() == null || !read.data().isArray()
                || read.coverage() == null || !read.coverage().path("complete").asBoolean(false)) {
            log.debug("Pré-investigation sur prévisions ignorée : relevé indisponible ou partiel ({})",
                    read.unavailable());
            lastRun.set(List.of());
            return List.of();
        }
        String effectiveTenant = (tenant == null || tenant.isBlank()) ? properties.tenant() : tenant;
        List<TriggeredBreach> triggered = new ArrayList<>();
        for (JsonNode row : read.data()) {
            JsonNode threshold = row.path("threshold");
            if (!threshold.path("breached").asBoolean(false)
                    || !"ACTIVE".equals(threshold.path("visibility").asText())) {
                continue;
            }
            String seriesId = threshold.path("seriesId").asText("");
            if (seriesId.isBlank()) {
                continue;
            }
            String direction = threshold.path("direction").asText("ABOVE");
            double limit = threshold.path("threshold").asDouble();
            long windowEndAt = row.path("windowEndAt").asLong(0L);
            String alertName = "PredictedBreach:" + seriesId;

            Map<String, String> scope = new LinkedHashMap<>();
            scope.put("series_id", seriesId);
            String env = row.path("environment").asText("");
            if (!env.isBlank()) {
                scope.put("environment", env);
            }
            String metricId = row.path("metricId").asText("");
            if (!metricId.isBlank()) {
                scope.put("metric_id", metricId);
            }

            Map<String, Object> alertPayload = new LinkedHashMap<>();
            alertPayload.put("kind", "PREDICTED_THRESHOLD_BREACH");
            alertPayload.put("series_id", seriesId);
            alertPayload.put("direction", direction);
            alertPayload.put("threshold", limit);
            alertPayload.put("window_end_at", windowEndAt);
            alertPayload.put("visibility", "ACTIVE");

            InvestigationEngine.Ingestion ingestion = engine.ingest(
                    effectiveTenant, SOURCE, alertName, scope, alertPayload);
            triggered.add(new TriggeredBreach(
                    seriesId, ingestion.investigation().id(), ingestion.attached(),
                    direction, limit, windowEndAt, now));
        }
        List<TriggeredBreach> snapshot = List.copyOf(triggered);
        lastRun.set(snapshot);
        return snapshot;
    }

    public List<TriggeredBreach> lastTriggered() {
        return lastRun.get();
    }
}
