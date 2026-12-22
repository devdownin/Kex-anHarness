// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.metricsync;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.kafka.MetricReconciliationContract;
import com.kex.agent.kafka.MetricReconciliationContract.Request;
import com.kex.agent.kafka.MetricReconciliationContract.Response;

/**
 * Le client HTTP de la réconciliation des métriques d'Explorer, sur les champs de
 * {@link MetricReconciliationContract} — ceux que le contrat vivant vérifie.
 *
 * <p>Deux échecs distincts, parce qu'ils ne se traitent pas pareil : {@link Unavailable} (Explorer
 * injoignable, en erreur, ou point d'entrée éteint) se reprend au cycle suivant avec le même
 * identifiant de commande ; {@link Refused} (requête refusée, jeton faux) attend un humain.
 */
public class ExplorerMetricsClient {

    /** Explorer ne répond pas, ou pas encore ce point d'entrée : réessayer ne coûte rien. */
    public static class Unavailable extends RuntimeException {

        Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Explorer a répondu non : réessayer à l'identique redonnerait non. */
    public static class Refused extends RuntimeException {

        Refused(String message) {
            super(message);
        }
    }

    private final HttpClient http;
    private final String baseUrl;
    private final Supplier<String> token;
    private final Duration timeout;
    private final ObjectMapper objectMapper;

    public ExplorerMetricsClient(String baseUrl, String token, Duration timeout, ObjectMapper objectMapper) {
        this(baseUrl, () -> token, timeout, objectMapper);
    }

    /** @param token lu à chaque requête : un jeton {@code client_credentials} se renouvelle entre deux appels */
    public ExplorerMetricsClient(String baseUrl, Supplier<String> token, Duration timeout, ObjectMapper objectMapper) {
        this(HttpClient.newBuilder().connectTimeout(timeout).build(), baseUrl, token, timeout, objectMapper);
    }

    ExplorerMetricsClient(HttpClient http, String baseUrl, String token, Duration timeout, ObjectMapper objectMapper) {
        this(http, baseUrl, () -> token, timeout, objectMapper);
    }

    ExplorerMetricsClient(HttpClient http, String baseUrl, Supplier<String> token, Duration timeout,
                          ObjectMapper objectMapper) {
        this.http = http;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.token = token;
        this.timeout = timeout;
        this.objectMapper = objectMapper;
    }

    public Response reconcile(String commandId, Request request) {
        HttpRequest.Builder builder;
        try {
            builder = request(MetricReconciliationContract.PATH)
                    .header("Content-Type", "application/json")
                    .header(MetricReconciliationContract.COMMAND_ID_HEADER, commandId)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(request)));
        } catch (IOException e) {
            throw new IllegalStateException("Commande de réconciliation non sérialisable", e);
        }
        HttpResponse<String> response = send(builder.build());
        int status = response.statusCode();
        if (status == 404) {
            throw new Unavailable("Explorer ne sert pas " + MetricReconciliationContract.PATH
                    + " (explorer.mcp.enabled et explorer.mcp.metric-reconciliation)", null);
        }
        if (status >= 500 || status == 429) {
            throw new Unavailable("Explorer a répondu " + status + " : " + abbreviate(response.body()), null);
        }
        if (status != 200) {
            throw new Refused("Explorer a refusé la commande (" + status + ") : " + abbreviate(response.body()));
        }
        try {
            return objectMapper.readValue(response.body(), Response.class);
        } catch (IOException e) {
            throw new Unavailable("Réponse d'Explorer illisible : " + e.getMessage(), e);
        }
    }

    /** Toutes les métriques d'Explorer, telles que {@code GET /api/metrics} les donne. */
    public List<JsonNode> metrics() {
        HttpResponse<String> response = send(request("/api/metrics").GET().build());
        if (response.statusCode() != 200) {
            throw new Unavailable("GET /api/metrics a répondu " + response.statusCode(), null);
        }
        try {
            JsonNode list = objectMapper.readTree(response.body());
            if (list == null || !list.isArray()) {
                throw new Unavailable("GET /api/metrics n'a pas rendu une liste", null);
            }
            List<JsonNode> metrics = new ArrayList<>();
            list.forEach(metrics::add);
            return metrics;
        } catch (IOException e) {
            throw new Unavailable("GET /api/metrics illisible : " + e.getMessage(), e);
        }
    }

    private HttpRequest.Builder request(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(timeout);
        String bearer;
        try {
            bearer = token.get();
        } catch (RuntimeException e) {
            // Le fournisseur d'identité est tombé, pas Explorer : la commande se reprend au cycle suivant.
            throw new Unavailable("jeton d'accès à Explorer non obtenu : " + e.getMessage(), e);
        }
        if (bearer != null && !bearer.isBlank()) {
            builder.header("Authorization", "Bearer " + bearer);
        }
        return builder;
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new Unavailable("Explorer injoignable (" + baseUrl + ") : " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("Appel à Explorer interrompu", e);
        }
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() > 300 ? body.substring(0, 300) + "…" : body;
    }
}
