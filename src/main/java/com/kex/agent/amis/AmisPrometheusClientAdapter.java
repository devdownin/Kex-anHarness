// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.SourceType;
import com.kex.agent.requirement.PrometheusClient;

/**
 * Adaptateur multi-Prometheus ({@link PrometheusClient}) pour {@code RequirementService} (§14.5 /
 * Lot 5.2). Route chaque requête PromQL via {@link PromqlGuard} (réécriture AST + injection des
 * {@code enforced_label_matchers} du locataire) puis {@link AmisPrometheusClient} (anti-SSRF,
 * {@code Redirect.NEVER}, CircuitBreaker & Bulkhead par source).
 *
 * <p>Préserve strictement la sémantique de conformité : absence de série, {@code NaN} ou
 * {@code ±Inf} renvoient {@link OptionalDouble#empty()} (jamais {@code 0}) ; panne, rejet du garde
 * ou réponse tronquée lèvent {@link PrometheusClient.Unavailable}.
 */
public final class AmisPrometheusClientAdapter extends PrometheusClient {

    private static final int DEFAULT_MAX_SERIES = 20;

    private final AmisStore store;
    private final PromqlGuard promqlGuard;
    private final AmisPrometheusClient prometheusClient;
    private final String tenantId;
    private final String sourceKey;
    private final String environment;
    private final Duration timeout;
    private final int maxSeries;

    public AmisPrometheusClientAdapter(AmisStore store,
                                       PromqlGuard promqlGuard,
                                       AmisPrometheusClient prometheusClient,
                                       ObjectMapper objectMapper,
                                       String tenantId,
                                       String sourceKey,
                                       String environment,
                                       Duration timeout) {
        this(store, promqlGuard, prometheusClient, objectMapper, tenantId, sourceKey, environment,
                timeout, DEFAULT_MAX_SERIES);
    }

    public AmisPrometheusClientAdapter(AmisStore store,
                                       PromqlGuard promqlGuard,
                                       AmisPrometheusClient prometheusClient,
                                       ObjectMapper objectMapper,
                                       String tenantId,
                                       String sourceKey,
                                       String environment,
                                       Duration timeout,
                                       int maxSeries) {
        super("http://amis-adapter.invalid", null,
                timeout == null ? PromqlGuard.DEFAULT_TIMEOUT : timeout, objectMapper);
        this.store = store;
        this.promqlGuard = promqlGuard;
        this.prometheusClient = prometheusClient;
        this.tenantId = tenantId;
        this.sourceKey = sourceKey;
        this.environment = environment;
        this.timeout = timeout == null ? PromqlGuard.DEFAULT_TIMEOUT : timeout;
        this.maxSeries = Math.max(1, maxSeries);
    }

    @Override
    public OptionalDouble query(String promql) {
        MonitoringSource source = resolvePrometheusSource()
                .orElseThrow(() -> new PrometheusClient.Unavailable(
                        "Aucune source PROMETHEUS AMIS active pour tenant=" + tenantId
                                + (sourceKey != null ? ", sourceKey=" + sourceKey : "")
                                + (environment != null ? ", env=" + environment : ""),
                        null));

        PromqlGuard.ValidatedQuery validated;
        try {
            validated = promqlGuard.validateInstant(promql, source.enforcedLabelMatchers(), timeout, maxSeries);
        } catch (PromqlGuard.PromqlRejectedException ex) {
            throw new PrometheusClient.Unavailable(
                    "Requête PromQL rejetée par PromqlGuard : " + ex.getMessage(), ex);
        }

        AmisPrometheusClient.InstantQueryResult result;
        try {
            result = prometheusClient.queryInstant(source, validated);
        } catch (AmisPrometheusClient.UnavailableException | AmisEndpointValidator.SecurityException ex) {
            throw new PrometheusClient.Unavailable(ex.getMessage(), ex);
        }

        if (result.truncated()) {
            throw new PrometheusClient.Unavailable(
                    "Résultat Prometheus tronqué : mesure ENF non concluante", null);
        }
        if (result.series().isEmpty()) {
            return OptionalDouble.empty();
        }
        if (result.series().size() > 1) {
            throw new PrometheusClient.Unavailable(
                    "Prometheus a rendu " + result.series().size() + " séries au lieu d'une", null);
        }
        return result.series().getFirst().value();
    }

    private Optional<MonitoringSource> resolvePrometheusSource() {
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
}
