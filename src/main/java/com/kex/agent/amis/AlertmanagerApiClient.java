// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.amis.AmisModels.MonitoringSource;
import com.kex.agent.amis.AmisModels.SuppressionState;

/**
 * Lecteur optionnel de l'API Alertmanager v2 ({@code GET /api/v2/alerts}, §5.5) : qualifie
 * {@link SuppressionState} ({@code NONE}, {@code SILENCED}, {@code INHIBITED}) afin de ne jamais
 * confondre une alerte silencée/inhibée avec une alerte perdue ou non routée. En cas
 * d'indisponibilité de l'API, retourne {@link Optional#empty()} pour un repli sûr vers
 * {@code SuppressionState.UNKNOWN}.
 */
public final class AlertmanagerApiClient {

    public record ObservedAmAlert(
            Map<String, String> labels,
            String fingerprint,
            SuppressionState suppression) {
        public ObservedAmAlert {
            labels = labels == null ? Map.of() : Map.copyOf(labels);
        }
    }

    private final HttpClient http;
    private final AmisEndpointValidator validator;
    private final ObjectMapper mapper;
    private final Map<String, String> outboundTokens = new ConcurrentHashMap<>();

    public AlertmanagerApiClient(AmisEndpointValidator validator, ObjectMapper mapper) {
        this(HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofSeconds(5))
                        .build(),
                validator, mapper);
    }

    AlertmanagerApiClient(HttpClient http, AmisEndpointValidator validator, ObjectMapper mapper) {
        this.http = http;
        this.validator = validator;
        this.mapper = mapper;
    }

    public void registerOutboundToken(String outboundAuthProfileRef, String bearerToken) {
        if (outboundAuthProfileRef != null && !outboundAuthProfileRef.isBlank()
                && bearerToken != null && !bearerToken.isBlank()) {
            outboundTokens.put(outboundAuthProfileRef, bearerToken);
        }
    }

    /**
     * Interroge {@code /api/v2/alerts} si {@code source.baseUrl()} est renseigné. Retourne
     * {@link Optional#empty()} si non configuré ou en cas d'erreur réseau/HTTP (dégradation sûre).
     */
    public Optional<List<ObservedAmAlert>> fetchAlerts(MonitoringSource source) {
        if (source == null || source.baseUrl() == null || source.baseUrl().isBlank()) {
            return Optional.empty();
        }
        try {
            URI uri = validator.validate(source.baseUrl());
            String base = uri.toString();
            if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            HttpRequest.Builder req = HttpRequest.newBuilder(
                            URI.create(base + "/api/v2/alerts?active=true&silenced=true&inhibited=true&unprocessed=false"))
                    .timeout(Duration.ofSeconds(8))
                    .GET();
            if (source.outboundAuthProfileRef() != null
                    && outboundTokens.containsKey(source.outboundAuthProfileRef())) {
                req.header("Authorization", "Bearer " + outboundTokens.get(source.outboundAuthProfileRef()));
            }
            HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                return Optional.empty();
            }
            JsonNode arr = mapper.readTree(resp.body());
            if (arr == null || !arr.isArray()) {
                return Optional.empty();
            }
            List<ObservedAmAlert> out = new ArrayList<>();
            for (JsonNode item : arr) {
                Map<String, String> labels = stringMap(item.get("labels"));
                String fp = item.path("fingerprint").asText(null);
                SuppressionState suppression = resolveSuppression(item.path("status"));
                out.add(new ObservedAmAlert(labels, fp, suppression));
            }
            return Optional.of(out);
        } catch (IOException | AmisEndpointValidator.SecurityException ex) {
            return Optional.empty();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    static SuppressionState resolveSuppression(JsonNode statusNode) {
        if (statusNode == null || statusNode.isMissingNode()) return SuppressionState.UNKNOWN;
        JsonNode silencedBy = statusNode.get("silencedBy");
        if (silencedBy != null && silencedBy.isArray() && !silencedBy.isEmpty()) {
            return SuppressionState.SILENCED;
        }
        JsonNode inhibitedBy = statusNode.get("inhibitedBy");
        if (inhibitedBy != null && inhibitedBy.isArray() && !inhibitedBy.isEmpty()) {
            return SuppressionState.INHIBITED;
        }
        if ("active".equalsIgnoreCase(statusNode.path("state").asText())) {
            return SuppressionState.NONE;
        }
        return SuppressionState.UNKNOWN;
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
}
